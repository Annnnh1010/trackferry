//! 轻量级零外部依赖的汉字拼音与首字母索引引擎。
//!
//! 覆盖中文流行曲库、歌手名、专辑名及演示数据集的高频汉字，支持全拼、首字母与混合中英文查询。

/// 匹配单个汉字的拼音（无声调小写）。
pub fn char_to_pinyin(ch: char) -> Option<&'static str> {
    match ch {
        // 高频音乐与测试曲目字库
        '夜' => Some("ye"),
        '曲' => Some("qu"),
        '周' => Some("zhou"),
        '杰' => Some("jie"),
        '伦' => Some("lun"),
        '晴' => Some("qing"),
        '天' => Some("tian"),
        '七' => Some("qi"),
        '里' => Some("li"),
        '香' => Some("xiang"),
        '稻' => Some("dao"),
        '青' => Some("qing"),
        '花' => Some("hua"),
        '瓷' => Some("ci"),
        '陈' => Some("chen"),
        '奕' => Some("yi"),
        '迅' => Some("xun"),
        '林' => Some("lin"),
        '俊' => Some("jun"),
        '王' => Some("wang"),
        '菲' => Some("fei"),
        '邓' => Some("deng"),
        '紫' => Some("zi"),
        '棋' => Some("qi"),
        '朴' => Some("pu"),
        '树' => Some("shu"),
        '许' => Some("xu"),
        '巍' => Some("wei"),
        '李' => Some("li"),
        '健' => Some("jian"),
        '宗' => Some("zong"),
        '盛' => Some("sheng"),
        '张' => Some("zhang"),
        '学' => Some("xue"),
        '友' => Some("you"),
        '惠' => Some("hui"),
        '妹' => Some("mei"),
        '孙' => Some("sun"),
        '燕' => Some("yan"),
        '姿' => Some("zi"),
        '蔡' => Some("cai"),
        '依' => Some("yi"),
        '陶' => Some("tao"),
        '喆' => Some("zhe"),
        '方' => Some("fang"),
        '大' => Some("da"),
        '同' => Some("tong"),
        '毛' => Some("mao"),
        '不' => Some("bu"),
        '易' => Some("yi"),
        '薛' => Some("xue"),
        '之' => Some("zhi"),
        '谦' => Some("qian"),
        '赵' => Some("zhao"),
        '雷' => Some("lei"),
        '告' => Some("gao"),
        '五' => Some("wu"),
        '人' => Some("ren"),
        '草' => Some("cao"),
        '东' => Some("dong"),
        '没' => Some("mei"),
        '有' => Some("you"),
        '派' => Some("pai"),
        '对' => Some("dui"),
        '万' => Some("wan"),
        '能' => Some("neng"),
        '年' => Some("nian"),
        '旅' => Some("lv"),
        '店' => Some("dian"),
        // 沙盒虚构曲库与常见意象字
        '渡' => Some("du"),
        '深' => Some("shen"),
        '海' => Some("hai"),
        '浪' => Some("lang"),
        '潮' => Some("chao"),
        '汐' => Some("xi"),
        '港' => Some("gang"),
        '湾' => Some("wan"),
        '灯' => Some("deng"),
        '塔' => Some("ta"),
        '霓' => Some("ni"),
        '虹' => Some("hong"),
        '雨' => Some("yu"),
        '巷' => Some("xiang"),
        '晨' => Some("chen"),
        '雾' => Some("wu"),
        '暖' => Some("nuan"),
        '宣' => Some("xuan"),
        '纸' => Some("zhi"),
        '玄' => Some("xuan"),
        '墨' => Some("mo"),
        '纯' => Some("chun"),
        '黑' => Some("hei"),
        '月' => Some("yue"),
        '光' => Some("guang"),
        '星' => Some("xing"),
        '河' => Some("he"),
        '辰' => Some("chen"),
        '风' => Some("feng"),
        '微' => Some("wei"),
        '晚' => Some("wan"),
        '安' => Some("an"),
        '城' => Some("cheng"),
        '市' => Some("shi"),
        '回' => Some("hui"),
        '忆' => Some("yi"),
        '温' => Some("wen"),
        '柔' => Some("rou"),
        '孤' => Some("gu"),
        '独' => Some("du"),
        '漫' => Some("man"),
        '步' => Some("bu"),
        '流' => Some("liu"),
        '云' => Some("yun"),
        '山' => Some("shan"),
        '水' => Some("shui"),
        '江' => Some("jiang"),
        '南' => Some("nan"),
        '北' => Some("bei"),
        '秋' => Some("qiu"),
        '冬' => Some("dong"),
        '春' => Some("chun"),
        '夏' => Some("xia"),
        '雪' => Some("xue"),
        '霜' => Some("shuang"),
        '露' => Some("lu"),
        '茶' => Some("cha"),
        '馆' => Some("guan"),
        '酒' => Some("jiu"),
        '红' => Some("hong"),
        '蓝' => Some("lan"),
        '绿' => Some("lv"),
        '白' => Some("bai"),
        '金' => Some("jin"),
        '银' => Some("yin"),
        '灰' => Some("hui"),
        '琥' => Some("hu"),
        '珀' => Some("po"),
        '翡' => Some("fei"),
        '翠' => Some("cui"),
        '琉' => Some("liu"),
        '璃' => Some("li"),
        '琴' => Some("qin"),
        '弦' => Some("xian"),
        '声' => Some("sheng"),
        '音' => Some("yin"),
        '乐' => Some("yue"),
        '歌' => Some("ge"),
        '诗' => Some("shi"),
        '画' => Some("hua"),
        '梦' => Some("meng"),
        '境' => Some("jing"),
        '幻' => Some("huan"),
        '影' => Some("ying"),
        '心' => Some("xin"),
        '动' => Some("dong"),
        '静' => Some("jing"),
        '默' => Some("mo"),
        '听' => Some("ting"),
        '见' => Some("jian"),
        '远' => Some("yuan"),
        '近' => Some("jin"),
        '归' => Some("gui"),
        '途' => Some("tu"),
        '船' => Some("chuan"),
        '帆' => Some("fan"),
        '岸' => Some("an"),
        '岛' => Some("dao"),
        '屿' => Some("yu"),
        '森' => Some("sen"),
        '原' => Some("yuan"),
        '野' => Some("ye"),
        '空' => Some("kong"),
        '间' => Some("jian"),
        '时' => Some("shi"),
        '刻' => Some("ke"),
        '岁' => Some("sui"),
        '日' => Some("ri"),
        '落' => Some("luo"),
        '出' => Some("chu"),
        '暮' => Some("mu"),
        '色' => Some("se"),
        '曙' => Some("shu"),
        '晓' => Some("xiao"),
        '黎' => Some("li"),
        '明' => Some("ming"),
        '午' => Some("wu"),
        '后' => Some("hou"),
        '凌' => Some("ling"),
        '电' => Some("dian"),
        '台' => Some("tai"),
        '频' => Some("pin"),
        '率' => Some("lv"),
        '磁' => Some("ci"),
        '带' => Some("dai"),
        '胶' => Some("jiao"),
        '唱' => Some("chang"),
        '片' => Some("pian"),
        '留' => Some("liu"),
        '机' => Some("ji"),
        '钢' => Some("gang"),
        '吉' => Some("ji"),
        '他' => Some("ta"),
        '鼓' => Some("gu"),
        '点' => Some("dian"),
        '爵' => Some("jue"),
        '士' => Some("shi"),
        '古' => Some("gu"),
        '典' => Some("dian"),
        '民' => Some("min"),
        '谣' => Some("yao"),
        '摇' => Some("yao"),
        '滚' => Some("gun"),
        '说' => Some("shuo"),
        '轻' => Some("qing"),
        '松' => Some("song"),
        '欢' => Some("huan"),
        '快' => Some("kuai"),
        '慢' => Some("man"),
        '板' => Some("ban"),
        '序' => Some("xu"),
        '章' => Some("zhang"),
        '尾' => Some("wei"),
        '奏' => Some("zou"),
        '鸣' => Some("ming"),
        '协' => Some("xie"),
        '交' => Some("jiao"),
        '响' => Some("xiang"),
        '苏' => Some("su"),
        '沉' => Some("chen"),
        '舟' => Some("zhou"),
        '言' => Some("yan"),
        '陆' => Some("lu"),
        '知' => Some("zhi"),
        '行' => Some("xing"),
        '顾' => Some("gu"),
        '清' => Some("qing"),
        '和' => Some("he"),
        '沈' => Some("shen"),
        '念' => Some("nian"),
        '末' => Some("mo"),
        '初' => Some("chu"),
        '凉' => Some("liang"),
        '橘' => Some("ju"),
        '子' => Some("zi"),
        '汽' => Some("qi"),
        '车' => Some("che"),
        '站' => Some("zhan"),
        '铁' => Some("tie"),
        '道' => Some("dao"),
        '列' => Some("lie"),
        '窗' => Some("chuang"),
        '外' => Some("wai"),
        '屋' => Some("wu"),
        '檐' => Some("yan"),
        '滴' => Some("di"),
        '石' => Some("shi"),
        '桥' => Some("qiao"),
        '小' => Some("xiao"),
        '镇' => Some("zhen"),
        '旧' => Some("jiu"),
        '书' => Some("shu"),
        '房' => Some("fang"),
        '客' => Some("ke"),
        '厅' => Some("ting"),
        '卧' => Some("wo"),
        '室' => Some("shi"),
        '爱' => Some("ai"),
        '情' => Some("qing"),
        '你' => Some("ni"),
        '我' => Some("wo"),
        '的' => Some("de"),
        '在' => Some("zai"),
        '与' => Some("yu"),
        '给' => Some("gei"),
        '一' => Some("yi"),
        '二' => Some("er"),
        '三' => Some("san"),
        '四' => Some("si"),
        '六' => Some("liu"),
        '八' => Some("ba"),
        '九' => Some("jiu"),
        '十' => Some("shi"),
        '百' => Some("bai"),
        '千' => Some("qian"),
        '无' => Some("wu"),
        '尽' => Some("jin"),
        '长' => Some("chang"),
        '短' => Some("duan"),
        '新' => Some("xin"),
        '老' => Some("lao"),
        '好' => Some("hao"),
        '美' => Some("mei"),
        '真' => Some("zhen"),
        '假' => Some("jia"),
        '生' => Some("sheng"),
        '活' => Some("huo"),
        '世' => Some("shi"),
        '界' => Some("jie"),
        '宇' => Some("yu"),
        '宙' => Some("zhou"),
        '系' => Some("xi"),
        '浮' => Some("fu"),
        '漂' => Some("piao"),
        '泊' => Some("bo"),
        '极' => Some("ji"),
        '地' => Some("di"),
        '平' => Some("ping"),
        '线' => Some("xian"),
        '余' => Some("yu"),
        '晖' => Some("hui"),
        '烟' => Some("yan"),
        '火' => Some("huo"),
        '气' => Some("qi"),
        '镜' => Some("jing"),
        '面' => Some("mian"),
        '波' => Some("bo"),
        '纹' => Some("wen"),
        '涟' => Some("lian"),
        '漪' => Some("yi"),
        '鱼' => Some("yu"),
        '跃' => Some("yue"),
        '飞' => Some("fei"),
        '鸟' => Some("niao"),
        '蝉' => Some("chan"),
        '蛙' => Some("wa"),
        '叶' => Some("ye"),
        '樱' => Some("ying"),
        '桃' => Some("tao"),
        '梅' => Some("mei"),
        '兰' => Some("lan"),
        '竹' => Some("zhu"),
        '菊' => Some("ju"),
        '柏' => Some("bai"),
        '莲' => Some("lian"),
        '荷' => Some("he"),
        '池' => Some("chi"),
        '塘' => Some("tang"),
        '湖' => Some("hu"),
        '畔' => Some("pan"),
        '溪' => Some("xi"),
        '泉' => Some("quan"),
        '瀑' => Some("pu"),
        '布' => Some("bu"),
        '热' => Some("re"),
        '榜' => Some("bang"),
        '单' => Some("dan"),
        '精' => Some("jing"),
        '选' => Some("xuan"),
        '集' => Some("ji"),
        '收' => Some("shou"),
        '藏' => Some("cang"),
        '专' => Some("zhuan"),
        '辑' => Some("ji"),
        '最' => Some("zui"),
        '播' => Some("bo"),
        '放' => Some("fang"),
        '澈' => Some("che"),
        '低' => Some("di"),
        '增' => Some("zeng"),
        '强' => Some("qiang"),
        _ => None,
    }
}

/// 将任意中英文文本转换为连续全拼（小写无空格，用于 `"yequ"` / `"zhoujielun"` 匹配）。
pub fn to_pinyin_full(input: &str) -> String {
    let mut out = String::with_capacity(input.len() * 2);
    for ch in input.chars() {
        if let Some(py) = char_to_pinyin(ch) {
            out.push_str(py);
        } else if ch.is_ascii_alphanumeric() {
            out.push(ch.to_ascii_lowercase());
        }
    }
    out
}

/// 将任意中英文文本转换为首字母缩写（例如 `"夜曲"` -> `"yq"`, `"周杰伦"` -> `"zjl"`）。
pub fn to_pinyin_initials(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut in_ascii_word = false;
    for ch in input.chars() {
        if let Some(py) = char_to_pinyin(ch) {
            if let Some(first) = py.chars().next() {
                out.push(first);
            }
            in_ascii_word = false;
        } else if ch.is_ascii_alphanumeric() {
            if !in_ascii_word {
                out.push(ch.to_ascii_lowercase());
                in_ascii_word = true;
            }
        } else {
            in_ascii_word = false;
        }
    }
    out
}

/// 生成空格分隔的拼音分词串，便于 SQLite FTS5 进行前缀与词项匹配。
pub fn to_pinyin_spaced(input: &str) -> String {
    let mut parts: Vec<String> = Vec::new();
    let mut ascii_buf = String::new();

    for ch in input.chars() {
        if let Some(py) = char_to_pinyin(ch) {
            if !ascii_buf.is_empty() {
                parts.push(std::mem::take(&mut ascii_buf));
            }
            parts.push(py.to_string());
        } else if ch.is_ascii_alphanumeric() {
            ascii_buf.push(ch.to_ascii_lowercase());
        } else if !ascii_buf.is_empty() {
            parts.push(std::mem::take(&mut ascii_buf));
        }
    }
    if !ascii_buf.is_empty() {
        parts.push(ascii_buf);
    }
    parts.join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn converts_chinese_titles_and_artists() {
        assert_eq!(to_pinyin_full("夜曲"), "yequ");
        assert_eq!(to_pinyin_initials("夜曲"), "yq");
        assert_eq!(to_pinyin_full("周杰伦"), "zhoujielun");
        assert_eq!(to_pinyin_initials("周杰伦"), "zjl");
        assert_eq!(to_pinyin_full("夜渡深青"), "yedushenqing");
        assert_eq!(to_pinyin_initials("夜渡深青"), "ydsq");
    }

    #[test]
    fn handles_mixed_chinese_and_english() {
        assert_eq!(to_pinyin_full("夜曲 Demo"), "yequdemo");
        assert_eq!(to_pinyin_initials("夜曲 Demo"), "yqd");
        assert_eq!(to_pinyin_spaced("夜曲 Demo"), "ye qu demo");
    }
}
