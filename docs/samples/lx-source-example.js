/**
 * @name 我的洛雪音源（模板）
 * @description 把平台歌曲换成播放地址，供 TrackFerry 用
 * @version 0.0.1
 * @author 你的名字
 * @homepage https://example.com
 */

// 洛雪（LX Music）自定义源脚本的模板：只做一件事——给一首平台歌曲换一个可播放地址。
// 搜索不在这里做，TrackFerry 用平台自己的搜索，只在平台压着不给时才来问这个脚本。
//
// 能用的宿主 API（其他一律没有，例如 require、fs、Buffer 全局对象）：
//   lx.request(url, options, callback)   options: method / headers / body / form / timeout
//                                        callback(err, resp, body)，body 是 JSON 时已解析
//   lx.utils.buffer.from / bufToString   编码支持 utf8 / hex / base64 / binary
//   lx.utils.crypto.md5 / randomBytes / aesEncrypt / rsaEncrypt
//   lx.utils.zlib.inflate / deflate（返回 Promise）
//   setTimeout / setInterval / clearTimeout / clearInterval / console

const { EVENT_NAMES, request, utils, on, send } = globalThis.lx

// 音质：TrackFerry 只会要 128k 或 320k（线上只投 MP3）。
const qualitys = {
  kw: ['128k', '320k'],
  kg: ['128k', '320k'],
  mg: ['128k', '320k'],
  wy: ['128k', '320k'],
}

const httpGet = (url, headers) =>
  new Promise((resolve, reject) => {
    request(url, { method: 'GET', headers: headers || {} }, (err, resp) => {
      if (err) return reject(new Error(String((err && err.message) || '请求失败')))
      resolve(resp.body)
    })
  })

// 每个平台：拿到 musicInfo（里面是这首歌在平台上的 ID）和音质，返回地址字符串。
const apis = {
  // 酷我：musicInfo.rid
  kw: {
    musicUrl: (musicInfo, quality) => {
      const br = quality === '128k' ? '128kmp3' : '320kmp3'
      const url =
        'https://mobi.kuwo.cn/mobi.s?f=web&source=kwplayer_ar_9.2.2.1&type=convert_url_with_sign&rid=' +
        musicInfo.rid +
        '&br=' +
        br
      return httpGet(url).then((data) => (data && data.data && data.data.url) || '')
    },
  },
  // 酷狗：musicInfo.hash
  kg: {
    musicUrl: (musicInfo) =>
      httpGet('https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=' + musicInfo.hash, {
        Referer: 'https://m.kugou.com/',
      }).then((data) => (data && data.url) || ''),
  },
  // 咪咕：musicInfo.copyrightId / contentId
  mg: {
    musicUrl: (musicInfo, quality) => {
      const url =
        'https://app.c.nf.migu.cn/MIGUM3.0/strategy/pc/listen/v1.0?scene=&netType=01&resourceType=2&copyrightId=' +
        musicInfo.copyrightId +
        '&contentId=' +
        musicInfo.contentId +
        '&toneFlag=' +
        (quality === '128k' ? 'PQ' : 'HQ')
      return httpGet(url, { channel: '014000D' }).then((data) => {
        const u = data && data.data && data.data.url
        return u ? (u.startsWith('//') ? 'https:' + u : u) : ''
      })
    },
  },
  // 网易云多半要登录态或专门算法，这里先不实现：模板里没写，inited 里也不声明，
  // 免得声明了却给不出地址，每次点网易云的会员歌都白等一次。
}

// 应用来要地址时调这里，必须返回 Promise。
on(EVENT_NAMES.request, ({ source, action, info }) => {
  const api = apis[source]
  if (!api) return Promise.reject(new Error('不支持的平台：' + source))
  switch (action) {
    case 'musicUrl':
      return api.musicUrl(info.musicInfo, info.type)
    default:
      return Promise.reject(new Error('不支持的操作：' + action))
  }
})

// 告诉应用这个脚本覆盖哪些平台、支持哪些音质。不写这里，TrackFerry 不会来问。
send(EVENT_NAMES.inited, {
  openDevTools: false,
  sources: {
    kw: { name: '酷我音乐', type: 'music', actions: ['musicUrl'], qualitys: qualitys.kw },
    kg: { name: '酷狗音乐', type: 'music', actions: ['musicUrl'], qualitys: qualitys.kg },
    mg: { name: '咪咕音乐', type: 'music', actions: ['musicUrl'], qualitys: qualitys.mg },
  },
})
