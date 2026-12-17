use jni::objects::{JByteBuffer, JClass, JFloatArray};
use jni::sys::{jboolean, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use tf_dsp::{DspSettings, SmoothEq, EQ_BAND_COUNT};

struct PcmStream {
    channels: usize,
    filters: Vec<SmoothEq>,
    window: [f32; 7],
}

impl PcmStream {
    fn configure(&mut self, mut settings: DspSettings) {
        for (index, filter) in self.filters.iter_mut().enumerate() {
            if index > 0 || self.channels == 1 {
                settings.balance = 0.0;
                settings.stereo_width = 0.0;
            }
            filter.set_settings(settings);
        }
    }

    fn process(&mut self, bytes: &mut [u8]) {
        let stats = &mut self.window;
        for frame in bytes.chunks_exact_mut(self.channels * 2) {
            for (filter, pair) in self.filters.iter_mut().zip(frame.chunks_mut(4)) {
                let mut samples = [0.0; 2];
                for (sample, raw) in samples.iter_mut().zip(pair.chunks_exact(2)) {
                    let input = i16::from_le_bytes([raw[0], raw[1]]);
                    *sample = input as f32 / 32768.0;
                    stats[0] = stats[0].max(sample.abs());
                    stats[1] += f32::from(input == i16::MIN || input == i16::MAX);
                }
                // 经过前视限幅器：要过线时平滑压整体增益，不削波形
                let before = filter.process_pair(&mut samples, true);
                for ((input, output), raw) in before
                    .into_iter()
                    .zip(samples)
                    .zip(pair.chunks_exact_mut(2))
                {
                    stats[2] = stats[2].max(input.abs());
                    stats[3] += f32::from(input.abs() > 1.0);
                    stats[4] = stats[4].max(output.abs());
                    stats[5] += f32::from(filter.limiting());
                    stats[6] += 1.0;
                    raw.copy_from_slice(&((output * 32768.0).round() as i16).to_le_bytes());
                }
            }
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeDspOpen(
    _env: JNIEnv,
    _class: JClass,
    rate: jint,
    channels: jint,
) -> jlong {
    if !(8000..=768000).contains(&rate) || !(1..=32).contains(&channels) {
        return 0;
    }
    Box::into_raw(Box::new(PcmStream {
        channels: channels as usize,
        filters: (0..(channels + 1) / 2)
            .map(|_| SmoothEq::new(rate as u32))
            .collect(),
        window: [0.0; 7],
    })) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeDspProcess(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    buffer: JByteBuffer,
    length: jint,
    parameters: JFloatArray,
    stats: JFloatArray,
) -> jboolean {
    let Some(stream) = (handle as *mut PcmStream).as_mut() else {
        return JNI_FALSE;
    };
    let size = length as usize;
    if length <= 0
        || size % (stream.channels * 2) != 0
        || size > env.get_direct_buffer_capacity(&buffer).unwrap_or_default()
        || env.get_array_length(&stats).unwrap_or_default() != 7
    {
        return JNI_FALSE;
    }
    let Ok(address) = env.get_direct_buffer_address(&buffer) else {
        return JNI_FALSE;
    };
    if !parameters.is_null() {
        let mut values = [0.0; EQ_BAND_COUNT + 6];
        if env.get_array_length(&parameters).unwrap_or_default() as usize != values.len()
            || env
                .get_float_array_region(&parameters, 0, &mut values)
                .is_err()
            || !values.iter().all(|value| value.is_finite())
        {
            return JNI_FALSE;
        }
        stream.configure(DspSettings {
            enabled: values[0] != 0.0,
            auto_preamp: values[1] != 0.0,
            preamp_db: values[2],
            bass_boost: values[3],
            stereo_width: values[4],
            balance: values[5],
            gains_db: std::array::from_fn(|index| values[index + 6]),
        });
    }
    stream.process(std::slice::from_raw_parts_mut(address, size));
    if env
        .set_float_array_region(&stats, 0, &stream.window)
        .is_err()
    {
        return JNI_FALSE;
    }
    stream.window.fill(0.0);
    JNI_TRUE
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_trackferry_nativeapp_core_TfCoreBridge_nativeDspClose(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut PcmStream));
    }
}
