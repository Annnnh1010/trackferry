// Thin client for the TrackFerry management API. Every mutating request carries the
// CSRF header the server requires for cookie sessions.
import { learnSources } from './route';
import { experienceVersion, notifyExperience, remoteEnabled, type Mode as ExperienceMode, type Experience } from './experience.ts';

/** 赞赏进度：仓库里 funding/progress.json 的内容，和它从哪里读到。 */
export interface Funding { raised: number; backers?: number; updated?: string; note?: string; goals: { at: number; title: string; detail?: string; was?: number; why?: string }[];
  from: 'self' | 'github' | 'mirror' | 'saved' | 'builtin'; fetched_ms?: number; error?: string; partners?: Partner[] }
/** One person on the list. Amounts are in fen; avatar is a file name under /api/about/partners/avatar/. */
export interface Partner { id: number; name: string; avatar?: string; message?: string; amount: number; count?: number; first_at?: string; last_at?: string }
export interface UpdateStatus { enabled: boolean; current: string; latest?: string; newer: boolean; url?: string; notes?: string; published?: string; checked_ms?: number; error?: string;
  proxy?: string; installable?: boolean; packaged?: boolean; early?: boolean; image?: string; failed?: string; install?: { phase: 'download' | 'check' | 'restart'; done?: number; total?: number; error?: string } }

export interface TVDevice { id: string; name: string; paired_at: string }

export interface TVRef { id?: number; online?: string; title?: string; artist?: string }
export interface TVTrack extends HereListed { online?: string }
export interface QueueScope { drift?: boolean; list?: string; playlist_id?: string; session_ms?: number }
export interface TVPlayback extends QueueScope { revision: string; entry: string; current: TVRef; index: number; count: number; position_ms: number; duration_ms: number; phase: 'idle' | 'paused' | 'buffering' | 'playing' | 'ended' | 'error'; seekable: boolean; volume?: number; mode: PlayMode; at_ms: number }
export interface TVOutput extends TVDevice { online: boolean; playback: TVPlayback; /** A DLNA or Chromecast device driven as a TV; absent for a TrackFerry TV. */ kind?: CastKind }
export type CastKind = 'dlna' | 'chromecast';
export interface CastDevice { id: string; name: string; kind: CastKind; model?: string; on: boolean; present: boolean; online: boolean }
export interface CastListing { devices: CastDevice[]; scanning: boolean; last_ms?: number; error?: string }
export interface TVSnapshot { playback: TVPlayback; items: TVTrack[] }
export interface TVCommand extends QueueScope { action: 'load' | 'insert' | 'play' | 'pause' | 'stop' | 'next' | 'previous' | 'seek' | 'jump' | 'mode' | 'remove' | 'volume'; items?: TVRef[]; index?: number; position_ms?: number; mode?: PlayMode; volume?: number; revision?: string; entry?: string; queue_mode?: 'next' | 'last'; source?: string; source_id?: string; name?: string; track_id?: number; ref?: string; only?: string; order?: string; track_ids?: number[] }
export interface TVResult { id: string; state: 'pending' | 'done' | 'failed' | 'superseded'; message?: string }

export interface HomeStatus { enabled: boolean; has_token: boolean; connected: number }
export type VoiceFormatMode = 'mp3' | 'lossless' | 'custom';
export type VoiceFormatKind = 'mp3' | 'lossless' | 'aac_ogg' | 'hires';

export interface VoiceFormatPrefs {
  mode: VoiceFormatMode;
  order: VoiceFormatKind[];
  mp3_speakers: { device_id: string; name: string }[];
}

export interface Playing { single: boolean; pool: 'library' | 'favorites'; hours: number }
export type Hush = 'normal' | 'strong' | 'wait';
/** How speakers are listened to: how often Xiaomi is asked what they heard. */
export interface Listening { listen: boolean; interval_ms: number; idle: boolean; idle_ms: number; quiet_min: number; sleep: boolean; sleep_from: string; sleep_to: string; together: boolean; clock?: NasClock }
/** The NAS's clock, which the sleep window is read by. */
export interface NasClock { zone: string; offset_min: number; now_ms: number }
/** One comment from 网易云. */
export interface SongComment { id: number; user: string; text: string; likes: number; at: number }
/** A page of a song's comments; matched is empty when the song was not found. */
export interface CommentsPage { on: boolean; matched?: 'id' | 'original' | 'cover'; by?: string; song?: string; total: number; items: SongComment[]; more: boolean; next?: number }
export interface CommentsPrefs { on: boolean; covers: boolean }
/** A music server people added, as one of the online platforms. */
export type ServerSource = `subsonic-${string}`;
export type OnlineSource = 'kuwo' | 'kugou' | 'migu' | 'netease' | ServerSource;

/** An album or an artist found online: opened, it is the list "album:netease:ID" / "artist:netease:ID". */
export interface OnlineShelf { kind: 'album' | 'artist'; id: string; source: string; origin?: string; name: string; artist?: string; cover?: string; songs?: number; albums?: number; released_ms?: number }
export type ShelfPage = { items: OnlineShelf[]; total: number; more: boolean; page: number };
export const shelfList = (s: OnlineShelf) => `${s.kind}:${s.source}:${s.id}`;
export interface OnlineSong { key: string; source: OnlineSource; origin?: string; title: string; artist: string; album?: string; cover?: string; duration_ms: number; restricted: boolean; note?: string; dead?: string }
/** Covers found online for the library: how far it is. */
export interface FillStatus { on: boolean; running: boolean; left: number; asked: number; found: number; last_ms?: number; missing: number }
export interface OnlineOutcome { source: string; state: string; detail?: string }
export interface Playlist { guid: string; name: string; /** 开着不止一个服务器时，歌单在哪一个上。 */ from?: string }
export interface PlaylistSource { id: string; name: string; can_create?: boolean }
export interface PlaylistListening { ordered: boolean; remember: boolean; by_title: boolean }
export interface PlaylistResume { ref: string; track_id?: number; online?: string; title: string; position_ms: number; index: number }
export interface PlaylistProgress { track_id?: number; online?: string; position_ms: number; finished?: boolean; session_ms: number; sampled_ms: number }
export interface WriteTarget extends PlaylistSource { status: 'changed' | 'unchanged' | 'queued' | 'skipped' | 'failed'; message?: string }
export interface FavoriteState { favorite: boolean; locations?: PlaylistSource[] | null; targets?: WriteTarget[] }
export interface ListManager { id: number; name: string }
/** 网易云的歌单同步过来的（mirror）和榜单（chart）只能看。 */
export interface ListInfo extends Playlist { coverId?: string; trackCount: number; local?: boolean; kind?: 'mirror' | 'chart'; read_only?: boolean; source?: string; liked?: boolean; synced_ms?: number; sync_error?: string; library?: number; can_manage?: boolean; managers?: ListManager[] }
export type EntryState = 'library' | 'online' | 'missing';
/** A song to keep: one of the library, or an online one by its key. */
export type SongRef = { track_id: number; key?: undefined } | { key: string; track_id?: undefined; title?: string; artist?: string; album?: string };
/** Where the favourites and playlists are kept: here, or on the library's server. feiniu: a server is linked. */
export interface ListsHome { home: 'local' | 'server'; feiniu: boolean; playlists: ListInfo[]; error?: string }
export interface ListEntry { ref: string; title: string; artist: string; album?: string; duration_ms?: number; state: EntryState; track?: Track; cover?: string; key?: string; source?: string; origin?: string; by_name?: boolean; why?: string; locations?: PlaylistSource[] }
export interface ListSummary { total: number; library: number; online: number; missing: number; by_name: number }
export interface ChartView extends ListInfo { key: string; title: string; summary: ListSummary; error?: string }
export interface ChartPlatform { key: string; name: string; charts: { platform: string; key: string; title: string }[]; plays: boolean }
export interface NeteaseMineList { id: string; name: string; cover?: string; count: number; liked?: boolean; owner?: string; mine?: boolean; followed?: string }
export type HookEvent = 'song.played' | 'song.started' | 'song.finished' | 'song.failed' | 'song.missing' | 'command' | 'list.synced' | 'list.sync_failed';
export type HookProvider = 'generic' | 'dingtalk' | 'feishu' | 'wecom' | 'slack' | 'discord' | 'telegram';
export interface HookConfig {
  url?: string;
  provider: HookProvider;
  name?: string;
  keyword?: string;
  events: HookEvent[];
  on: boolean;
  signing_secret?: string;
  clear_signing_secret?: boolean;
  bot_token?: string;
  chat_id?: string;
  thread_id?: number;
  templates?: Partial<Record<HookEvent, string>>;
}
export interface Hook extends Omit<HookConfig, 'signing_secret' | 'clear_signing_secret' | 'bot_token'> {
  id: string;
  secret?: string;
  target: string;
  has_signing_secret: boolean;
}
export interface HookResult { at_ms: number; hook: string; url: string; event: string; ok: boolean; status?: number; error?: string; tries: number; cancelled?: boolean; sample?: boolean }
export type HookTemplateFields = Partial<Record<HookEvent, string[]>>;
/** What can be sent to a speaker to play. */
export type Collection = { source: 'library_random' } | { source: 'favorites'; id?: string } | { source: 'playlist' | 'album'; id: string; /** only the library's songs of the list */ only?: 'library'; /** an album's songs by their titles */ order?: 'title' } | { source: 'artist'; name: string };
export type Single = { source: 'track'; track_id: number } | { source: 'online'; id: string; title?: string; artist?: string };
/** Online songs in the order shown, played from one of them: what a search typed as an artist or an album found. */
export type SongList = { source: 'songs'; list: string; songs: { key?: string; track_id?: number; title: string; artist: string }[]; start: number };
export type Sendable = ((Collection | { source: 'picks'; name?: string; track_ids: number[] }) & { track_id?: number; ref?: string; position_ms?: number }) | Single | SongList;
export type Press = 'play' | 'pause' | 'stop' | 'next' | 'previous' | 'mode' | 'volume' | 'wake' | 'seek';
export type PlayMode = 'loop' | 'shuffle' | 'one' | 'order';
export interface Controls { state: 'playing' | 'paused' | 'idle'; volume: number | null; mode: PlayMode | ''; queue: { list: string; at: number; total: number; next: string[]; by?: string } | null }

/** 一首在线歌的预载情况：已备好、在准备、放不了，以及实际用的那一份（别家或 Subsonic 服务器代放时）。 */
export interface Prep { state?: 'ready' | 'asking' | 'dead'; why?: string; as?: { source: string; origin?: string; key: string } }
/** A song that comes: where it stands on the list, or which wish it is. */
export interface Coming { wish?: number; at: number; id: number; title: string; artist: string; cover?: string; duration_ms?: number; source?: string; origin?: string; online?: string; prep?: Prep }
export interface Queue { on: boolean; list: string; total: number; aside: boolean; mode: PlayMode | ''; wishes: Coming[]; songs: Coming[]; left: number }
export interface HereListed { id: number; online?: string; ref?: string; source?: string; origin?: string; title: string; artist: string; album?: string; album_id?: string; cover?: string; duration_ms: number }

export type Mode = 'off' | 'observe' | 'takeover';

export type RoutePin = '' | 'home' | 'away';

export type StereoPlayAPI = '' | 'url' | 'music_type' | 'music';

export interface StereoPair {
  id: string;
  name: string;
  lead_device_id: string;
  peer_device_id: string;
  play_api: StereoPlayAPI;
  play_api_method?: string;
  verified: boolean;
  lead_name: string;
  peer_name: string;
  lead_hardware: string;
  peer_hardware: string;
  lead_mode: Mode;
  peer_mode: Mode;
  lead_online: boolean;
  peer_online: boolean;
  created_at: string;
  updated_at: string;
}

export interface StereoPairDraft {
  id?: string;
  name: string;
  lead_device_id: string;
  peer_device_id: string;
  play_api: Exclude<StereoPlayAPI, ''>;
  verified: boolean;
}

export interface Device {
  device_id: string;
  name: string;
  alias: string;
  model: string;
  hardware: string;
  miot_did: string;
  presence: string;
  mode: Mode;
  route_pin?: RoutePin;
  route_learned?: 'home' | 'away' | '';
  play_api_learned?: 'music' | 'url' | '';
  has_both_routes?: boolean;
  first_seen_at: string;
  last_seen_at: string;
  in_account: boolean;
  /** config.yaml permits choosing takeover for this speaker. */
  takeover_allowed: boolean;
  /** Wake can be pressed from here. */
  can_wake: boolean;
  /** Xiao AI can be silenced through Mi Home. */
  can_hush: boolean;
  hush: Hush;
  /** Lossless songs reach it as MP3. */
  mp3: boolean;
  /** ffmpeg is there, so mp3 can be turned on. */
  can_mp3: boolean;
  /** A library server (飞牛音乐, Navidrome, Jellyfin, Emby) is linked: it converts its own songs, ffmpeg or not. */
  server_mp3: boolean;
  /** 带屏音箱自定义静态默认封面 audio_id（空为默认）。 */
  cover_audio_id?: string;
  /** 该型号是否通过 player_play_music 推流（支持带屏默认封面）。 */
  uses_music_api?: boolean;
  /** What this model's firmware does differently. */
  notes: { kind: string; text: string }[];
}

export interface LogEntry {
  seq: number;
  time: string;
  level: 'debug' | 'info' | 'warn' | 'error';
  topic?: string;
  message: string;
  attrs?: Record<string, string>;
}

export interface ConfigImportOptions {
  restore_credentials?: boolean;
  subsonic_url_map?: Record<string, string>;
}

export interface ConfigImportReport {
  dry_run: boolean;
  applied_settings: number;
  skipped_settings?: string[];
  applied_devices: string[];
  skipped_devices: string[];
  applied_subsonic: string[];
  pending_subsonic: string[];
  imported_alarms: string[];
  skipped_alarms: string[];
  has_credentials?: boolean;
  credential_items?: string[];
  restored_creds?: string[];
  restart_recommended?: boolean;
  subsonic_urls?: { id: string; name: string; url: string }[];
}

export type AlarmRepeat = 'once' | 'weekdays' | 'cn_workday' | 'cn_restday' | 'cn_holiday';
export type AlarmSourceKind = 'favorites' | 'list' | 'chart' | 'track' | 'online';
export type AlarmEndMode = 'once' | 'repeat_count' | 'duration';

export interface CalendarStatus {
  years: number[];
  checked_at?: string;
  error?: string;
}

export interface AlarmPreviewItem {
  date: string;
  time: string;
  weekday: string;
  note?: string;
}

export interface AlarmActive {
  alarm_id: number;
  device_id: string;
  status: 'ringing' | 'snoozed';
  started_at: string;
  snooze_until?: string;
  round: number;
  test?: boolean;
  current_label?: string;
}

export interface Alarm {
  id: number;
  name: string;
  enabled: boolean;
  device_id: string;
  device_name?: string;
  hour: number;
  minute: number;
  repeat_kind: AlarmRepeat;
  weekdays_mask: number;
  source_kind: AlarmSourceKind;
  source_ref: string;
  source_label: string;
  shuffle: boolean;
  end_mode: AlarmEndMode;
  end_value: number;
  volume: number;
  restore_volume: boolean;
  conflict_mode: 'interrupt' | 'skip';
  fallback_tone: boolean;
  last_run_at?: string;
  last_status?: string;
  last_error?: string;
  next?: AlarmPreviewItem[];
  calendar_warning?: string;
  active?: AlarmActive | null;
  can_edit?: boolean;
  created_by?: number;
  created_by_name?: string;
}

export type AlarmDraft = Omit<Alarm, 'id' | 'device_name' | 'last_run_at' | 'last_status' | 'last_error' | 'next' | 'calendar_warning' | 'active' | 'can_edit' | 'created_by' | 'created_by_name'>;

/** 只挑闹钟本身的设置：列表里带回的音箱名、下次响铃、运行状态等不能原样提交，服务端会拒收多余字段。 */
export function alarmDraft(a: AlarmDraft): AlarmDraft {
  return {
    name: a.name, enabled: a.enabled, device_id: a.device_id, hour: a.hour, minute: a.minute,
    repeat_kind: a.repeat_kind, weekdays_mask: a.weekdays_mask, source_kind: a.source_kind,
    source_ref: a.source_ref, source_label: a.source_label, shuffle: a.shuffle, end_mode: a.end_mode,
    end_value: a.end_value, volume: a.volume, restore_volume: a.restore_volume,
    conflict_mode: a.conflict_mode, fallback_tone: a.fallback_tone,
  };
}

export type SyncOutcome = 'ok' | 'empty' | 'relink_required' | 'error';

export interface SyncInfo {
  at: string;
  outcome: SyncOutcome;
  count: number;
  variant?: string;
  error?: string;
  error_kind?: string;
}

export type QRState = 'pending' | 'confirming' | 'linked' | 'expired' | 'failed';

export interface QRStatus {
  id: string;
  state: QRState;
  expires_at: string;
  error?: string;
  error_kind?: string;
  sync?: SyncInfo;
}

export type PasswordState = 'need_captcha' | 'need_verify' | 'linked';

export interface PasswordStatus {
  id: string;
  state: PasswordState;
  account: string;
  message?: string;
  captcha_rev?: number;
  verify_url?: string;
  verify_type?: 'phone' | 'email';
  expires_at: string;
  sync?: SyncInfo;
}

/** What a finished login (QR or password) reports. */
export interface LinkResult {
  sync?: SyncInfo;
}

export interface Account {
  linked: boolean;
  user_id?: string;
  linked_at?: string;
  token_obtained_at?: string;
  relink_required: boolean;
  last_sync?: SyncInfo;
}

export type NativeNote = '' | 'silent' | 'spoke' | 'playing';

export interface Command {
  id: number;
  device_id: string;
  device_name: string;
  query: string;
  answer: string;
  answer_types: string[];
  upstream_ms: number;
  prev_poll_ms: number;
  seen_ms: number;
  stale: boolean;
  intent_kind: 'song' | 'version' | 'favorite' | 'list' | 'artist' | 'random' | 'control';
  intent_title?: string;
  intent_artist?: string;
  intent_control?: string;
  stage: string;
  native_note: NativeNote;
  /** null until routed (or recorded before routing existed). */
  route: Route | null;
}

/** Online audio: about 128 kbps, or 320 kbps where the platform has it. */
export type Quality = 'standard' | 'high';

export type LayerName = 'library' | 'kuwo' | 'kugou' | 'migu' | 'netease' | 'xiaomi' | ServerSource;
export type LayerState = 'hit' | 'miss' | 'ambiguous' | 'restricted' | 'error' | 'timeout' | 'disabled' | 'open' | 'skipped' | 'asking';

export interface Candidate {
  title: string;
  artist: string;
  origin?: string;
  detail?: string;
  duration_ms?: number;
  cover?: string;
}

export interface Layer {
  name: LayerName;
  state: LayerState;
  ms: number;
  opinion?: boolean;
  detail?: string;
  candidates: Candidate[];
}

/** What a song really plays as, read from the file or the stream. */
/** from: the original's label when this is a smaller copy made of it for the web player. */
export interface SongTech { format: string; kbps?: number; sample_rate?: number; bits?: number; tier: 'hires' | 'lossless' | 'high' | 'standard' | ''; label: string; known: boolean; from?: string; origin?: 'folder' | 'feiniu' | 'server'; origin_name?: string; brand?: string; upstream?: string; /** 在线歌实际放的音源：别家代放时才有 */ source?: string }
/** One copy of the song: a file of the library or one platform's. */
export interface SongVersion { track_id?: number; online?: string; source: NonNullable<Route['source']>; origin?: string; title: string; artist: string; album?: string; cover?: string; duration_ms: number; tech: SongTech; error?: string }

export interface Route {
  /** Watch-only: nothing was played. */
  preview: boolean;
  decision: 'local' | 'online' | 'native';
  reason?: string;
  source?: 'library' | OnlineSource;
  origin?: string;
  title?: string;
  artist?: string;
  path?: string;
  track_id?: number;
  /** Key of the online song, to play it again. */
  online?: string;
  cover?: string;
  album?: string;
  duration_ms?: number;
  /** Other singers of the same title in the library. */
  others?: string[];
  list?: string;
  /** What the decision rests on. */
  basis?: { name: string; text: string }[];
  layers: Layer[];
  ms: number;
}

export interface Track {
  id: number;
  path: string;
  root: string;
  size: number;
  title: string;
  artist: string;
  album: string;
  duration_ms: number;
  format: string;
  sample_rate: number;
  bits: number;
  tagged: boolean;
  cover?: string;
  album_id?: string;
  favorite?: boolean;
  added_ms?: number;
  /** Found by one misheard character, as nothing matched what was typed. */
  near?: boolean;
}

export interface Album { id: string; name: string; artist: string; cover: string; tracks: number; added_ms: number }
export interface Artist { name: string; cover: string; tracks: number }
export interface CatalogPage<T> { items: T[]; page: number; pages: number; total: number }
export interface Shelf { newest: Album[] | null; wall: Album[] | null; artists: Artist[] | null; favorites: Track[] | null; picks: Track[] | null; albums: number }

export interface FeiniuServer { base: string; name: string; version: string; gate: boolean }
export interface FeiniuDiscovery {
  servers: FeiniuServer[];
  relay: boolean;
  reason?: 'unreachable' | 'unexpected' | 'unavailable';
  http_base?: string;
}

export interface Feiniu {
  code: boolean;
  linked: boolean;
  base?: string;
  user?: string;
  server?: string;
  version?: string;
  linked_at?: string;
  expired?: boolean;
  error?: string;
}
/** 曲库的两个来源各自的开关，存在服务器上。 */
export interface LibrarySources {
  /** 开着的服务器里排在最前的那个（飞牛音乐、Navidrome、Jellyfin、Emby 之一），没有就是空。 */
  server?: LibraryKind;
  /** 开着的来源，排在前面的优先：同一首歌几处都有时显示、先放它的那份。'files' 是音乐文件夹。 */
  order: (LibraryKind | 'files')[];
  servers: { kind: LibraryKind; name: string; linked: boolean; on: boolean }[];
  feiniu: boolean; folder: boolean; linked: boolean; folder_allowed: boolean; folder_why?: 'packaged' | 'not_docker' | 'missing';
}
export type LibraryKind = 'feiniu' | 'navidrome' | 'jellyfin' | 'emby';
/** 除飞牛音乐外能当曲库的服务器。 */
export type MediaKind = Exclude<LibraryKind, 'feiniu'>;
export interface MediaView { kind: MediaKind; name: string; linked: boolean; ready: boolean; url?: string; user?: string; key?: boolean; server_name?: string; server_version?: string; linked_ms?: number; error?: string }
export type MediaStep = 'address' | 'connect' | 'signin' | 'library';
export interface MediaReport { ok: boolean; steps: { name: MediaStep; ok: boolean; detail?: string; ms: number }[]; error?: string; server?: MediaView }
export interface FeiniuInfo { feiniu: Feiniu; suggested: string; use?: LibrarySources }
export type NetworkRoute = 'home' | 'away';

export interface NetworkDeviceStatus {
  id: string;
  name: string;
  platform: string;
  app_version?: string;
  status: 'ready' | 'need_open' | 'need_update';
  synced_away_url?: string;
  last_seen_at?: string;
}

export interface NetworkState {
  home_url: string;
  away_url: string;
  away_client_ok: boolean;
  away_stream_ok: boolean;
  away_verified: boolean;
  has_both: boolean;
  current_route: NetworkRoute;
  can_transcode: boolean;
  can_edit: boolean;
  using_away: boolean;
  /** 新地址还没验证时，各设备仍在用的旧地址 */
  away_in_use?: string;
  prefill_away?: string;
  suggest_home_url?: string;
  ip_changed_url?: string;
  devices?: NetworkDeviceStatus[];
}

export interface NetworkCheckResult {
  url: string;
  status: 'both_ok' | 'stream_only' | 'client_only' | 'other_service' | 'unreachable';
  client_ok: boolean;
  stream_ok: boolean;
  other_service?: boolean;
  insecure_http?: boolean;
  can_save: boolean;
  needs_verify?: boolean;
  message: string;
  detail?: string;
  ms: number;
}

export interface NetworkVerifyStart {
  id: string;
  verify_url: string;
  expires_at: string;
}

export interface PublicURL { url: string; ok: boolean; from: '' | 'page' | 'config'; config: string }
export interface PublicURLCheck { url: string; ok: boolean; why?: 'unreachable' | 'other' | 'status'; status?: number; detail?: string; ms: number }

export interface RootReport {
  name: string;
  tracks: number;
  by_name: number;
  unreadable: number;
  damaged: number;
  error?: string;
  samples: string[];
}

export interface ScanReport {
  started_ms: number;
  finished_ms?: number;
  error?: string;
  added: number;
  removed: number;
  /** many：开着不止一个来源，各服务器的报告在 parts 里，文件夹的在 roots 里。 */
  source?: LibraryKind | 'files' | 'off' | 'many';
  total?: number;
  skipped?: number;
  skipped_by?: Record<string, number>;
  skipped_some?: Record<string, string[]>;
  roots: RootReport[];
  parts?: ScanReport[];
}

/** 一次同步里某个来源自己的那份报告；没读它就是 null。 */
export function reportOf(r: ScanReport | null | undefined, source: LibraryKind | 'files'): ScanReport | null {
  if (!r) return null;
  if (r.source === source) return r;
  if (source === 'files') return r.source === 'many' ? { ...r, parts: undefined, total: undefined, skipped: undefined, skipped_by: undefined, skipped_some: undefined } : null;
  return r.parts?.find((p) => p.source === source) ?? null;
}

/** 一份报告读进曲库的歌数（合并重复之前）。 */
export const songsIn = (r: ScanReport | null | undefined) => (r?.roots ?? []).reduce((a, x) => a + x.tracks, 0);

/** The mounted music folder, checked at most once a minute. */
export interface MusicFolder {
  path: string;
  readable: boolean;
  read_only: boolean;
  top_level_entries: number;
  note?: string;
  /** "missing": nothing is mounted there. */
  error?: string;
}

export interface LibraryStatus {
  running: boolean;
  seen: number;
  tracks: number;
  artists: number;
  last: ScanReport | null;
  /** Minutes between two syncs; 0 is never. */
  every_minutes?: number;
  progress?: ScanReport;
  /** The folder has read empty since then (ms) while tracks are still indexed. */
  empty_since?: number;
}

/** A song played from a platform. */
export interface Missing { title: string; artist: string; plays: number; last_ms: number; owned: boolean; /** 在哪些网易云歌单里。 */ lists?: string[] }
export interface CacheStatus {
  mounted: boolean; fallback?: string; folder: string; index: string;
  on: boolean; bytes: number; songs: number; free_bytes?: number; disk_bytes?: number;
  last?: { at_ms: number; ok: boolean; title: string; reason?: string };
  /** 每个来源（netease、subsonic-<id>…）存了多少 */
  by?: Record<string, { songs: number; bytes: number }>;
}
export type SpaceKind = 'mp3' | 'covers' | 'thumbs' | 'db';
export interface StorageStatus {
  data: { dir: string; free_bytes?: number; disk_bytes?: number };
  /** 缓存目录：package 是飞牛应用设置里选的（换目录去那里改），mount 是 Docker 挂的 /cache（各项在这页选）。 */
  cache_dir?: { dir: string; by: 'package' | 'mount'; free_bytes?: number; disk_bytes?: number } | null;
  /** 飞牛应用包（不是 Docker）。 */
  packaged?: boolean;
  songs: CacheStatus | null;
  parts: { kind: SpaceKind; path: string; bytes: number; files: number; clearable: boolean; place: 'data' | 'cache'; movable: boolean }[];
  /** where the converted copies go; can_cache: a cache disk is mounted to choose */
  transcode?: { place: 'data' | 'cache'; can_cache: boolean };
  /** 听过的歌存在哪：缓存目录或数据目录；can_cache：有缓存目录可以选 */
  songs_place?: { place: 'data' | 'cache'; can_cache: boolean };
  /** One for every cache, songs included; -1: none. */
  limit_mb: number;
  used_bytes: number;
}

export interface NeteaseAccount { linked: boolean; name?: string; vip: boolean; linked_ms?: number; expired: boolean }
export interface NeteaseQR { state: 'waiting' | 'scanned' | 'expired' | 'done'; account: NeteaseAccount }

export interface SourceHealth {
  source: OnlineSource;
  /** What people named it: a music server they added. */
  label?: string;
  kind?: 'subsonic';
  /** The software of a music server: navidrome, gonic… */
  brand?: string;
  /** 用户自己换的角标图（data URL）。 */
  badge?: string;
  enabled: boolean;
  ok: number;
  failed: number;
  last_ms: number;
  last_at_ms: number;
  last_error?: string;
  open_until_ms?: number;
}

/** 洛雪（LX Music）自定义源：不在平台列表里，是包在平台外面的一层取链兜底。 */
export interface LXStatus {
  /** 页面上的开关；关掉就不再问脚本，平台只给自己那份地址。 */
  on: boolean;
  /** 脚本这次起来了没有。 */
  ready: boolean;
  /** 脚本自己报的名字。 */
  name?: string;
  /** 脚本认哪些平台：kw、kg、mg、wy… */
  platforms?: string[];
  /** 没起来的原因，给页面直接看。 */
  error?: string;
}

export interface Intent {
  kind: string;
  title?: string;
  artist?: string;
  control?: string;
}

export type WatchState = 'starting' | 'listening' | 'error' | 'paused' | 'unsupported';

export interface WatchStatus {
  device_id: string;
  name: string;
  state: WatchState;
  last_poll_at?: string;
  last_ok_at?: string;
  error?: string;
  recorded: number;
  ignored: number;
  since: string;
  idle?: boolean;
}

export interface ObserverStatus {
  paused?: string;
  interval_ms: number;
  devices: WatchStatus[];
}

export type RunOutcome = 'running' | 'confirmed' | 'fetched' | 'dispatched' | 'failed' | 'cancelled';

export interface RunStep {
  step: string;
  at_ms: number;
  ok: boolean;
  detail?: string;
}

export interface Guide { verbs: string[]; polite: string[]; tails: string[]; not_music: string[]; controls: Record<string, string[]>; yes: Example[]; no: Example[] }
export interface Example { say: string; then: string; kind: string }
export type Reading = Intent & { verb?: string; word?: string; why: 'song' | 'artist' | 'random' | 'control' | 'version' | 'favorite' | 'list' | 'no_verb' | 'not_music' | 'empty' };

export interface TakeoverRun {
  id: number;
  device_id: string;
  device_name: string;
  command_id?: number;
  kind: 'test' | 'command' | 'push';
  song?: { track_id: number; title: string; artist: string; album?: string; cover?: string; duration_ms?: number; list?: string; online?: string; source?: string; origin?: string; mp3?: boolean };
  source: string;
  started_ms: number;
  upstream_ms?: number;
  finished_ms?: number;
  outcome: RunOutcome;
  detail?: string;
  steps: RunStep[];
}

export interface SessionUser {
  id: number;
  username?: string;
  name: string;
  role: 'admin' | 'member';
}

export interface SessionCan {
  settings: boolean;
  alarm_devices: '*' | string[];
  manage_lists: 'all' | 'some';
}

export interface UserRecord {
  id: number;
  username: string;
  display_name: string;
  role: 'admin' | 'member';
  disabled: boolean;
  created_at: string;
  device_count: number;
  list_ids: string[];
  alarm_devices: string[];
  experience_policy?: 'local_only' | 'switchable';
}

export interface UserDevice {
  kind: 'web' | 'client';
  id: string;
  name: string;
  platform?: string;
  last_seen_at?: string;
  last_link?: string;
  created_at?: string;
  current?: boolean;
}

export interface Session {
  experience?: Experience;
  server_id?: string;
  setup_required: boolean;
  /** 飞牛应用包的安装。 */
  packaged?: boolean;
  /** 还没设密码时服务端直接给的初始化码；只有飞牛应用包会给，设好就没了。 */
  setup_code?: string;
  authenticated: boolean;
  multi_user?: boolean;
  user?: SessionUser;
  can?: SessionCan;
  build: { version: string; commit: string };
}

/** A music server as the settings page sees it: never its password. */
export interface MusicServer {
  id: string;
  source: ServerSource;
  name: string;
  url: string;
  user: string;
  type?: string;
  server_version?: string;
  added_ms: number;
  /** 服务器不收令牌，只能把密码本身存下来。 */
  password?: boolean;
  /** 听过的歌像平台的歌一样存到本机。 */
  keep: boolean;
  keep_mp3: boolean;
  cast_mp3: boolean;
  /** 用户自己换的角标图（data URL），空着就用服务器软件的徽标。 */
  badge?: string;
  health: SourceHealth;
}
export type AcquireLayout = 'flat' | 'title_first' | 'artist_dir' | 'nested' | 'track_nested';
export interface AcquireSettings {
  /** 收藏在线歌时自动转存，扫描后点亮曲库服务器上的红心 */
  auto_favorite: boolean;
  /** 在线歌加入曲库服务器歌单时先转存再写入 */
  auto_playlist: boolean;
  /** 落盘后通知曲库服务器扫描 */
  auto_scan: boolean;
  /** 存到哪个位置（AcquirePlace.id）；空着时用第一个默认可用的 */
  place: string;
  /** 下载目录下的子文件夹；空为直接放在下载目录 */
  subdir: string;
  layout: AcquireLayout;
  prefer_quality: 'lossless' | 'high';
  duplicate_policy: 'skip' | 'upgrade';
  embed_tags: boolean;
  embed_cover: boolean;
  embed_lyrics: boolean;
  lrc: boolean;
  save_album_cover: boolean;
}
export interface AcquireTarget { kind: string; name: string; on: boolean }
/** 转存的歌能放的一个位置：只列出已经有的目录。 */
export interface AcquirePlace { id: string; label: string; root: string; says: string; mounted: boolean; writable: boolean; free_bytes?: number }
export interface AcquireDirInfo {
  dir: string;
  effective_dir: string;
  /** 此刻在用的位置 */
  place: string;
  places?: AcquirePlace[];
  mounted: boolean;
  writable: boolean;
  subsonic_ready: boolean;
  subsonic_count: number;
  ready: boolean;
  uid: number;
  gid: number;
  free_bytes?: number;
  disk_bytes?: number;
  downloaded_files: number;
  downloaded_bytes: number;
  targets: AcquireTarget[];
  /** 从哪几台音乐服务器下载 */
  from?: { source: string; name: string; type?: string }[];
  scanning: boolean;
  error?: string;
}
export type AcquireTaskStatus = 'queued' | 'downloading' | 'tagging' | 'scanning' | 'done' | 'existed' | 'failed';
export interface AcquireTask {
  id: string;
  key?: string;
  source?: string;
  origin?: string;
  title: string;
  artist: string;
  album?: string;
  status: AcquireTaskStatus;
  message?: string;
  saved_path?: string;
  format?: string;
  bytes?: number;
  track_id?: number;
  want_favorites?: string[];
  want_playlists?: string[];
  created_ms: number;
  updated_ms: number;
}
export interface AcquireOverview {
  settings: AcquireSettings;
  status: AcquireDirInfo;
  tasks: AcquireTask[];
}
export interface AcquireSongReq {
  key?: string;
  title?: string;
  artist?: string;
  album?: string;
}
export interface ServerDraft { name: string; url: string; user: string; password: string }
export type ServerStep = 'address' | 'connect' | 'signin' | 'library' | 'search';
export interface ServerReport {
  ok: boolean;
  base?: string;
  name?: string;
  info?: { type?: string; server_version?: string; api: string; open_subsonic: boolean; songs?: number; scanning?: boolean; token: boolean };
  steps: { name: ServerStep; ok: boolean; detail?: string; ms: number }[];
  samples: { title: string; artist: string; album?: string; note?: string }[];
  error?: string;
}
export interface MusicServers { servers: MusicServer[]; max: number }

export class ApiError extends Error {
  status: number;
  code: string;
  detail?: string;
  constructor(status: number, code: string, message: string, detail?: string) {
    super(message);
    this.status = status;
    this.code = code;
    this.detail = detail;
  }
}

/** Called when any request finds the session gone, so the app can show the login page. */
let onUnauthorized: () => void = () => {};
export function setUnauthorizedHandler(f: () => void) {
  onUnauthorized = f;
}

async function request<T>(method: string, path: string, body?: unknown, signal?: AbortSignal, cache?: RequestCache, negotiated = false): Promise<T> {
  const headers: Record<string, string> = { 'X-Requested-With': 'trackferry' };
  const version = experienceVersion();
  if (!remoteEnabled() && /^\/api\/(?:devices|tv|cast|observer|commands|takeover|xiaomi|alarms|playing|listening|sources|acquire|feiniu|library\/missing|intent|route|public-url|home|live)(?:[/?]|$)/.test(path))
    throw new ApiError(403, 'local_only', '当前使用纯听模式');
  if (path === '/api/session' || negotiated) headers['X-TrackFerry-Experience'] = '1';
  const file = body instanceof Blob ? body : undefined;
  if (body !== undefined) headers['Content-Type'] = file ? file.type || 'application/octet-stream' : 'application/json';
  let res: Response;
  try {
    res = await fetch(path, {
      method,
      headers,
      credentials: 'same-origin',
      signal,
      cache,
      body: file ?? (body === undefined ? undefined : JSON.stringify(body)),
    });
  } catch (error) {
    if (signal?.aborted) throw error;
    throw new ApiError(0, 'offline', '连不上 TrackFerry，请确认 NAS 上的服务在运行');
  }
  if (version !== experienceVersion()) throw new DOMException('登录状态已变化', 'AbortError');
  if (res.status === 204) return undefined as T;
  let data: any = null;
  try {
    data = await res.json();
  } catch {
    /* non-JSON error page */
  }
  if (version !== experienceVersion()) throw new DOMException('登录状态已变化', 'AbortError');
  if (!res.ok) {
    if (res.status === 403 && data?.error === 'local_only') notifyExperience();
    if (res.status === 401 && !path.startsWith('/api/login') && !path.startsWith('/api/password') && !path.startsWith('/api/me/password') && !path.startsWith('/api/xiaomi/password') && !(path === '/api/feiniu' && method === 'POST')) onUnauthorized();
    throw new ApiError(res.status, data?.error ?? 'http_' + res.status, data?.message ?? (res.status >= 502 && res.status <= 504 ? 'TrackFerry 这会儿没回话，可能正在重启，稍后再试' : res.status >= 500 ? 'TrackFerry 出了点问题，稍后再试' : `没办成（${res.status}）`), data?.detail);
  }
  // 只认平台状态表和服务器列表：搜歌结果里的 sources 不带角标，拿它当「没角标」会把角标清掉。
  if (Array.isArray(data?.sources) && data.sources.every((x: { source?: unknown; ok?: unknown }) => typeof x?.source === 'string' && typeof x?.ok === 'number')) {
    learnSources(data.sources.map((x: { source: string; label?: string; brand?: string; badge?: string; enabled?: boolean }) => ({ ...x, badge: x.badge ?? '' })));
  }
  if (Array.isArray(data?.servers) && typeof data?.max === 'number' && data.servers.every((x: { source?: unknown }) => typeof x?.source === 'string')) {
    const list = data.servers as { source: string; name?: string; type?: string; badge?: string; health?: { enabled?: boolean } }[];
    learnSources(list.map((x) => ({ source: x.source, label: x.name, brand: x.type, badge: x.badge ?? '', enabled: x.health?.enabled })), true);
  }
  return data as T;
}

/** Counts changes to which online sources are on: what they found before is not kept past one. */
export const sources = { turn: 0 };

export type NativeAppTarget = 'android' | 'windows';
export type NativeAppPackage = {
  version: string;
  phase: '' | 'download' | 'ready' | 'failed';
  done?: number;
  total?: number;
  error?: string;
  error_code?: 'asset_missing' | 'signature_invalid' | 'release_unreachable' | 'app_storage';
  size?: number;
  sha256?: string;
};
function nativeUpdateQuery(platform: NativeAppTarget) {
  return new URLSearchParams({ platform, arch: platform === 'android' ? 'universal' : 'x64' });
}
export function nativeAppFileURL(platform: NativeAppTarget) {
  return `/api/client/v1/update/app/file?${nativeUpdateQuery(platform)}`;
}

export const api = {
  nativeAppPackage: (platform: NativeAppTarget, signal: AbortSignal) =>
    request<{ app: NativeAppPackage }>('GET', `/api/client/v1/update?${nativeUpdateQuery(platform)}`, undefined, signal, 'no-store'),
  prepareNativeApp: (platform: NativeAppTarget, signal: AbortSignal) =>
    request<NativeAppPackage>('POST', `/api/client/v1/update/app?${nativeUpdateQuery(platform)}`, undefined, signal),
  tech: (ref: { track?: number; online?: string; kbps?: number; codec?: string }, signal?: AbortSignal) => request<SongTech>('GET', `/api/tech?${ref.track ? `track=${ref.track}${ref.kbps ? `&kbps=${ref.kbps}${ref.codec === 'aac' ? '&codec=aac' : ''}` : ''}` : `online=${encodeURIComponent(ref.online ?? '')}`}`, undefined, signal),
  versions: (title: string, artist: string, fresh = false, signal?: AbortSignal) => request<{ versions: SongVersion[] }>('GET', `/api/versions?${new URLSearchParams({ title, artist, ...(fresh ? { fresh: '1' } : {}) })}`, undefined, signal),
  speakerHandoff: (id: string, signal?: AbortSignal) => request<QueueScope & { run_id: number; items: TVRef[]; tracks: TVTrack[]; index: number; position_ms: number; mode: PlayMode }>('GET', `/api/devices/${encodeURIComponent(id)}/handoff`, undefined, signal),
  speakerReceive: (id: string, items: TVRef[], index: number, position_ms: number, scope: QueueScope & { mode: PlayMode }, signal?: AbortSignal) => request<{ run_id: number; took?: string }>('POST', `/api/devices/${encodeURIComponent(id)}/handoff`, { items, index, position_ms, ...scope }, signal),
  speakerHandoffPause: (id: string, run_id: number, signal?: AbortSignal) => request<void>('POST', `/api/devices/${encodeURIComponent(id)}/handoff/pause`, { run_id }, signal),
  tvOutputs: (signal?: AbortSignal) => request<{ devices: TVOutput[]; now_ms?: number; pairing?: { id: string; name: string } | null }>('GET', '/api/tv/outputs', undefined, signal),
  tvSnapshot: (id: string, signal?: AbortSignal) => request<TVSnapshot>('GET', `/api/tv/outputs/${encodeURIComponent(id)}/snapshot`, undefined, signal),
  tvCommand: (id: string, command: TVCommand, signal?: AbortSignal) => request<TVResult>('POST', `/api/tv/outputs/${encodeURIComponent(id)}/commands`, command, signal),
  tvCommandStatus: (id: string, command: string, signal?: AbortSignal) => request<TVResult>('GET', `/api/tv/outputs/${encodeURIComponent(id)}/commands/${encodeURIComponent(command)}`, undefined, signal),
  tvCancel: (id: string, command: string) => request<void>('DELETE', `/api/tv/outputs/${encodeURIComponent(id)}/commands/${encodeURIComponent(command)}`),
  castList: (signal?: AbortSignal) => request<CastListing>('GET', '/api/cast', undefined, signal),
  castScan: () => request<CastListing>('POST', '/api/cast/scan'),
  castSet: (id: string, on: boolean) => request<CastListing>('PUT', `/api/cast/${encodeURIComponent(id)}`, { on }),
  tvDevices: (signal?: AbortSignal) => request<{ devices: TVDevice[] }>('GET', '/api/tv/devices', undefined, signal),
  pairTV: (code: string, password?: string) => request<TVDevice>('POST', '/api/tv/devices', { code, password }),
  renameTV: (id: string, name: string) => request<TVDevice>('PUT', `/api/tv/devices/${encodeURIComponent(id)}`, { name }),
  revokeTV: (id: string) => request<void>('DELETE', `/api/tv/devices/${encodeURIComponent(id)}`),
  update: () => request<UpdateStatus>('GET', '/api/update'),
  funding: (refresh = false) => request<Funding>('GET', refresh ? '/api/about/funding?refresh=1' : '/api/about/funding', undefined, undefined, refresh ? 'no-store' : undefined),
  checkUpdate: () => request<UpdateStatus>('POST', '/api/update'),
  updateProxy: (proxy: string) => request<UpdateStatus>('PUT', '/api/update/proxy', { proxy }),
  installUpdate: () => request<UpdateStatus>('POST', '/api/update/install'),
  earlyUpdate: (on: boolean) => request<UpdateStatus>('PUT', '/api/update/early', { on }),
  session: () => request<Session>('GET', '/api/session'),
  setExperience: (mode: ExperienceMode, signal?: AbortSignal) => request<{ experience: Experience }>('PUT', '/api/me/experience', { mode }, signal),
  experienceMembers: () => request<{ users: UserRecord[] }>('GET', '/api/users', undefined, undefined, 'no-store', true),
  setExperiencePolicy: (id: number, experience_policy: Experience['policy']) => request<UserRecord>('PATCH', `/api/users/${id}`, { experience_policy }, undefined, 'no-store', true),
  addExperienceMember: (body: { username: string; display_name: string; password: string; experience_policy: Experience['policy'] }) =>
    request<UserRecord>('POST', '/api/users', body, undefined, 'no-store', true),
  setup: (setup_code: string, password: string) => request('POST', '/api/setup', { setup_code, password }),
  publicURL: (fresh = false) => request<PublicURL>('GET', '/api/public-url', undefined, undefined, fresh ? 'no-store' : undefined),
  setPublicURL: (url: string) => request<PublicURL>('PUT', '/api/public-url', { url }),
  clearPublicURL: () => request<PublicURL>('PUT', '/api/public-url', { empty: true }),
  checkPublicURL: (url: string) => request<PublicURLCheck>('POST', '/api/public-url/check', { url }),
  network: () => request<NetworkState>('GET', '/api/network'),
  checkNetwork: (url: string) => request<NetworkCheckResult>('POST', '/api/network/check', { url }),
  startNetworkVerify: (url: string) => request<NetworkVerifyStart>('POST', '/api/network/verify/start', { url }),
  networkVerifyStatus: (id: string) => request<{ verified: boolean; stream_ok: boolean; expired: boolean }>('GET', `/api/network/verify-status/${encodeURIComponent(id)}`),
  saveHomeURL: (url: string, empty = false) => request<NetworkState>('PUT', '/api/network/home', empty ? { empty: true } : { url }),
  saveAwayURL: (payload: { url: string; client_ok?: boolean; stream_ok?: boolean; verified?: boolean; verify_id?: string; allow_http?: boolean; force_unverified?: boolean }) =>
    request<NetworkState>('PUT', '/api/network/away', payload),
  deleteAwayURL: () => request<NetworkState>('DELETE', '/api/network/away'),
  login: (password: string, remember: boolean, username?: string) => request('POST', '/api/login', { ...(username ? { username } : {}), password, remember }),
  logout: () => request('POST', '/api/logout'),
  changePassword: (current: string, next: string) => request('PUT', '/api/me/password', { current, new: next }),
  meDevices: () => request<{ devices: UserDevice[] }>('GET', '/api/me/devices'),
  kickMeDevice: (kind: 'web' | 'client', devId: string) => request<void>('DELETE', `/api/me/devices/${kind}/${encodeURIComponent(devId)}`),
  users: () => request<{ users: UserRecord[] }>('GET', '/api/users', undefined, undefined, 'no-store', true),
  createUser: (d: { username: string; display_name: string; password: string; experience_policy?: 'local_only' | 'switchable' }) => request<UserRecord>('POST', '/api/users', d, undefined, undefined, true),
  updateUser: (id: number, d: { username?: string; display_name?: string; disabled?: boolean; experience_policy?: 'local_only' | 'switchable' }) => request<UserRecord>('PATCH', `/api/users/${id}`, d, undefined, undefined, true),
  resetUserPassword: (id: number, password: string) => request<{ ok: boolean }>('PUT', `/api/users/${id}/password`, { password }),
  deleteUser: (id: number) => request<void>('DELETE', `/api/users/${id}`),
  userDevices: (id: number) => request<{ devices: UserDevice[] }>('GET', `/api/users/${id}/devices`),
  kickUserDevice: (id: number, kind: 'web' | 'client', devId: string) => request<void>('DELETE', `/api/users/${id}/devices/${kind}/${encodeURIComponent(devId)}`),
  userAlarmDevices: (id: number) => request<{ device_ids: string[] }>('GET', `/api/users/${id}/alarm-devices`),
  setUserAlarmDevices: (id: number, device_ids: string[]) => request<{ device_ids: string[] }>('PUT', `/api/users/${id}/alarm-devices`, { device_ids }),
  setListManagers: (id: string, user_ids: number[]) => request<{ managers: ListManager[] }>('PUT', `/api/lists/${encodeURIComponent(id)}/managers`, { user_ids }),

  xiaomi: () => request<{ account: Account; qr?: QRStatus }>('GET', '/api/xiaomi'),
  unlink: () => request<{ account: Account }>('DELETE', '/api/xiaomi'),
  startQR: () => request<QRStatus>('POST', '/api/xiaomi/qr'),
  qr: () => request<QRStatus>('GET', '/api/xiaomi/qr'),
  cancelQR: () => request<void>('DELETE', '/api/xiaomi/qr'),
  startPassword: (account: string, password: string) => request<PasswordStatus>('POST', '/api/xiaomi/password', { account, password }),
  passwordStatus: () => request<PasswordStatus>('GET', '/api/xiaomi/password'),
  cancelPassword: () => request<void>('DELETE', '/api/xiaomi/password'),
  submitCaptcha: (code: string) => request<PasswordStatus>('POST', '/api/xiaomi/password/captcha', { code }),
  refreshCaptcha: () => request<PasswordStatus>('POST', '/api/xiaomi/password/captcha/refresh'),
  submitVerify: (code: string) => request<PasswordStatus>('POST', '/api/xiaomi/password/verify', { code }),

  devices: () => request<{ devices: Device[]; takeover_supported: boolean }>('GET', '/api/devices'),
  sync: () => request<{ sync: SyncInfo; devices: Device[]; takeover_supported: boolean }>('POST', '/api/devices/sync'),
  observer: () => request<ObserverStatus>('GET', '/api/observer'),
  commands: (before = 0, limit = 50) => request<{ commands: Command[] }>('GET', `/api/commands?limit=${limit}${before ? `&before=${before}` : ''}`),
  setNativeNote: (id: number, native_note: NativeNote) => request<Command>('PATCH', `/api/commands/${id}`, { native_note }),
  takeoverRuns: (limit = 10) => request<{ runs: TakeoverRun[]; stream_ready: boolean }>('GET', `/api/takeover/runs?limit=${limit}`),
  takeoverTest: (id: string, source: 'tone' | 'library') => request<TakeoverRun>('POST', `/api/devices/${encodeURIComponent(id)}/takeover-test`, { source }),
  library: () => request<{ library: LibraryStatus; every_minutes: number; sources: SourceHealth[]; quality?: Quality; folder?: MusicFolder; use?: LibrarySources; fill?: FillStatus; lx?: LXStatus; ffmpeg?: boolean; server_mp3?: boolean; cast_mp3?: boolean }>('GET', '/api/library'),
  setLibrarySource: (which: 'feiniu' | 'folder', on: boolean) => request<{ sources: LibrarySources }>('PUT', '/api/library/sources', { [which]: on }),
  setLibraryOrder: (order: (LibraryKind | 'files')[]) => request<{ sources: LibrarySources }>('PUT', '/api/library/sources', { order }),
  setLibraryServer: (kind: LibraryKind, on: boolean) => request<{ sources: LibrarySources }>('PUT', '/api/library/sources', { server: { kind, on } }),
  libraryServers: () => request<{ libraries: MediaView[]; sources: LibrarySources }>('GET', '/api/library/servers'),
  /** 用户名加密码登录；Jellyfin、Emby 也可以给 key（控制台里建的 API 密钥），不给密码。 */
  linkLibraryServer: (kind: MediaKind, d: { url: string; user: string; password?: string; key?: string }) => request<{ report: MediaReport; libraries?: MediaView[]; sources?: LibrarySources }>('POST', `/api/library/servers/${kind}`, d),
  unlinkLibraryServer: (kind: MediaKind) => request<{ libraries: MediaView[]; sources: LibrarySources }>('DELETE', `/api/library/servers/${kind}`),
  shelf: () => request<Shelf>('GET', '/api/library/shelf'),
  album: (id: string, order?: 'title') => request<{ album: Album; tracks: Track[]; listening?: PlaylistListening; random_excluded?: boolean; resume?: PlaylistResume | null }>('GET', `/api/library/albums/${encodeURIComponent(id)}${order ? `?order=${order}` : ''}`),
  artist: (name: string) => request<{ artist?: Artist; tracks: Track[] | null }>('GET', `/api/library/artist?name=${encodeURIComponent(name)}`),
  artists: (page: number, sort: 'name' | 'tracks' | 'added', signal: AbortSignal) =>
    request<CatalogPage<Artist>>('GET', `/api/library/artists?page=${page}&sort=${sort}`, undefined, signal),
  albums: (page: number, sort: 'name' | 'tracks' | 'added', signal: AbortSignal) =>
    request<CatalogPage<Album>>('GET', `/api/library/albums?page=${page}&sort=${sort}`, undefined, signal),
  /** 全部歌曲，每页 50 首；sort 只认 name（歌名）和 added（最近收录）。 */
  tracks: (page: number, sort: 'name' | 'tracks' | 'added', signal: AbortSignal) =>
    request<CatalogPage<Track>>('GET', `/api/library/tracks?page=${page}&sort=${sort}`, undefined, signal),
  lyrics: (id: number) => request<{ track: Track; lyrics: string; offset_ms?: number; from?: string }>('GET', `/api/library/tracks/${id}/lyrics`),
  comments: (q: { title: string; artist: string; online?: string; tab?: 'hot' | 'new'; offset?: number }, signal?: AbortSignal) => {
    const u = new URLSearchParams({ title: q.title, artist: q.artist, tab: q.tab ?? 'hot', offset: String(q.offset ?? 0) });
    if (q.online) u.set('online', q.online);
    return request<CommentsPage>('GET', `/api/comments?${u}`, undefined, signal);
  },
  commentsSettings: () => request<CommentsPrefs>('GET', '/api/comments/settings'),
  setCommentsSettings: (p: Partial<CommentsPrefs>) => request<CommentsPrefs>('PUT', '/api/comments/settings', p),
  onlinePrepared: (songs: { key: string; title: string; artist: string }[]) => request<Record<string, Prep>>('POST', '/api/online/prepared', { songs }),
  onlineLyrics: (key: string) => request<{ lyrics: string; offset_ms?: number; from?: string }>('GET', `/api/online/lyrics?key=${encodeURIComponent(key)}`),
  setFill: (on: boolean) => request<{ fill: FillStatus }>('PUT', '/api/library/fill', { on }),
  setLyricsOffset: (id: number, offset_ms: number) => request<unknown>('PUT', `/api/library/tracks/${id}/lyrics`, { offset_ms }),
  isFavorite: (id: number) => request<FavoriteState>('GET', `/api/library/tracks/${id}/favorite`),
  favorite: (id: number, on: boolean, targets?: string[]) => request<FavoriteState>('PUT', `/api/library/tracks/${id}/favorite`, { on, targets }),
  feiniu: () => request<FeiniuInfo>('GET', '/api/feiniu'),
  linkFeiniu: (base: string, user: string, password: string, code: string) => request<FeiniuInfo>('POST', '/api/feiniu', { base, user, password, code }),
  discoverFeiniu: (signal?: AbortSignal) => request<FeiniuDiscovery>('GET', '/api/feiniu/discover', undefined, signal),
  unlinkFeiniu: () => request<FeiniuInfo>('DELETE', '/api/feiniu'),
  searchLibrary: (q: string) => request<{ tracks: Track[] | null; artists?: Artist[] | null; albums?: Album[] | null }>('GET', `/api/library/search?q=${encodeURIComponent(q)}`),
  missing: () => request<{ songs: Missing[] }>('GET', '/api/library/missing'),
  dismissMissing: (title: string, artist: string, back = false) => request<{ songs: Missing[] }>('POST', '/api/library/missing/dismiss', { title, artist, back }),
  addToPlaylist: (guid: string, song: SongRef) => request<{ changed: boolean; queued?: boolean }>('POST', `/api/library/playlists/${encodeURIComponent(guid)}/tracks`, song),
  isOnlineFavorite: (key: string) => request<FavoriteState>('GET', `/api/library/online/favorite?key=${encodeURIComponent(key)}`),
  favoriteOnline: (key: string, on: boolean, targets?: string[]) => request<FavoriteState>('PUT', '/api/library/online/favorite', { key, on, targets }),
  listsHome: () => request<ListsHome>('GET', '/api/lists'),
  setListsHome: (home: ListsHome['home']) => request<{ home: ListsHome['home'] }>('PUT', '/api/lists/home', { home }),
  copyLists: () => request<{ favorites: number; lists: number; songs: number }>('POST', '/api/lists/copy-feiniu'),
  createList: (name: string, source = 'local') => request<ListInfo>('POST', '/api/lists', { name, source }),
  addToPlaylists: (ids: string[], song: SongRef) => request<{ targets: WriteTarget[] }>('POST', '/api/lists/playlist-writes', { ids, song }),
  renameList: (id: string, name: string) => request<{ name: string }>('PATCH', `/api/lists/${encodeURIComponent(id)}`, { name }),
  removeFromList: (id: string, ref: string) => request<{ changed: boolean }>('DELETE', `/api/lists/${encodeURIComponent(id)}/items`, { ref }),
  cache: () => request<CacheStatus>('GET', '/api/cache'),
  setCacheLimit: (limit_mb: number) => request<CacheStatus>('PUT', '/api/cache', { limit_mb }),
  setCacheSongs: (on: boolean) => request<CacheStatus>('PUT', '/api/cache', { on }),
  clearCache: () => request<CacheStatus>('DELETE', '/api/cache'),
  storage: () => request<StorageStatus>('GET', '/api/storage'),
  clearStorage: (kind: SpaceKind | 'songs') => request<StorageStatus>('DELETE', `/api/storage/${kind}`),
  setTranscodePlace: (place: 'data' | 'cache') => request<StorageStatus>('PUT', '/api/storage/transcode', { place }),
  setSongsPlace: (place: 'data' | 'cache') => request<StorageStatus>('PUT', '/api/storage/songs', { place }),
  setEvery: (minutes: number) => request<unknown>('PUT', '/api/library/every', { minutes }),
  scanLibrary: () => request<{ started: boolean }>('POST', '/api/library/scan'),
  forgetEmpty: () => request<{ started: boolean }>('POST', '/api/library/forget-empty'),
  guide: () => request<Guide>('GET', '/api/intent'),
  explain: (text: string) => request<Reading>('POST', '/api/intent', { text }),
  tryRoute: (text: string) => request<{ intent: Intent; route: Route }>('POST', '/api/route/try', { text }),
  servers: () => request<MusicServers>('GET', '/api/sources/subsonic'),
  tryServer: (d: ServerDraft, id?: string, signal?: AbortSignal) => request<ServerReport>('POST', '/api/sources/subsonic/try', { ...d, id: id || undefined }, signal),
  saveServer: (d: ServerDraft, id?: string) => request<MusicServers & { server: MusicServer; report: ServerReport }>(id ? 'PUT' : 'POST', id ? `/api/sources/subsonic/${encodeURIComponent(id)}` : '/api/sources/subsonic', d),
  setServerBadge: (id: string, badge: string) => request<MusicServers>('PUT', `/api/sources/subsonic/${encodeURIComponent(id)}/badge`, { badge }),
  /** 榜单上按歌名找到的歌，在开着的服务器上找一遍：在哪台、原本来自哪个平台。 */
  keepServer: (id: string, prefs: { keep?: boolean; mp3?: boolean; cast_mp3?: boolean }) => request<MusicServers>('PUT', `/api/sources/subsonic/${encodeURIComponent(id)}/keep`, prefs),
  deleteServer: (id: string) => request<MusicServers>('DELETE', `/api/sources/subsonic/${encodeURIComponent(id)}`),
  acquire: (signal?: AbortSignal) => request<AcquireOverview>('GET', '/api/acquire', undefined, signal),
  saveAcquireSettings: (settings: AcquireSettings) => request<AcquireOverview>('PUT', '/api/acquire/settings', settings),
  enqueueAcquire: (songs: AcquireSongReq[], opts: { favorite?: boolean; favorites?: string[]; playlists?: string[] } = {}) =>
    request<{ tasks: AcquireTask[]; overview: AcquireOverview }>('POST', '/api/acquire/tasks', { songs, ...opts }),
  enqueueMissing: (limit = 50) =>
    request<{ queued: number; tasks: AcquireTask[]; overview: AcquireOverview }>('POST', '/api/acquire/missing', { limit }),
  retryAcquire: (id = '') =>
    request<{ tasks: AcquireTask[]; overview: AcquireOverview }>('POST', '/api/acquire/tasks/retry', id ? { id } : {}),
  scanAcquire: () => request<{ ok: boolean; overview: AcquireOverview }>('POST', '/api/acquire/scan'),
  clearAcquireTasks: () =>
    request<{ removed: number; overview: AcquireOverview }>('DELETE', '/api/acquire/tasks'),
  netease: () => request<NeteaseAccount>('GET', '/api/sources/netease/account'),
  neteaseLogout: () => request<NeteaseAccount>('DELETE', '/api/sources/netease/account'),
  neteaseSignIn: (cookie: string) => request<NeteaseAccount>('POST', '/api/sources/netease/account', { cookie }),
  neteaseStart: () => request<{ url: string }>('POST', '/api/sources/netease/qr'),
  neteaseQR: () => request<NeteaseQR>('GET', '/api/sources/netease/qr'),
  neteaseCancel: () => request<void>('DELETE', '/api/sources/netease/qr'),
  setQuality: (quality: Quality) => request<{ quality: Quality }>('PUT', '/api/sources/quality', { quality }),
  setCastMP3: (mp3: boolean) => request<{ cast_mp3: boolean }>('PUT', '/api/library/cast', { mp3 }),
  sources: () => request<{ sources: SourceHealth[] }>('GET', '/api/sources'),
  setSource: (name: string, enabled: boolean) => { sources.turn++; return request<{ sources: SourceHealth[] }>('PATCH', `/api/sources/${name}`, { enabled }).finally(() => { sources.turn++; }); },
  setLX: (on: boolean) => request<{ lx: LXStatus }>('PATCH', '/api/sources/lx', { on }),
  press: (id: string, action: Press, with_: { volume?: number; mode?: PlayMode; position?: number; run_id?: number } = {}, signal?: AbortSignal) => request<void>('POST', `/api/devices/${encodeURIComponent(id)}/control`, { action, ...with_ }, signal),
  controls: (id: string) => request<Controls>('GET', `/api/devices/${encodeURIComponent(id)}/control`),
  queue: (id: string, from = 0) => request<Queue>('GET', `/api/devices/${encodeURIComponent(id)}/queue?from=${from}`).then((q) => {
    if (!Array.isArray(q?.songs) || !Array.isArray(q.wishes)) throw new ApiError(502, 'bad_answer', '读不到播放列表，TrackFerry 可能要更新');
    return q;
  }),
  queuePlay: (id: string, s: Coming) => request<void>('POST', `/api/devices/${encodeURIComponent(id)}/queue`, { action: 'play', wish: s.wish, at: s.at, id: s.id }),
  queueRemove: (id: string, s: Coming | null) => request<void>('POST', `/api/devices/${encodeURIComponent(id)}/queue`, s ? { action: 'remove', wish: s.wish, at: s.at, id: s.id } : { action: 'remove', now: true }),
  hereList: (what: { source: string; id?: string; name?: string }) => request<{ list: string; songs: HereListed[]; playlist_id?: string; listening?: PlaylistListening; resume?: PlaylistResume | null }>('GET', `/api/here?${new URLSearchParams(Object.entries(what).filter(([, v]) => v) as [string, string][])}`),
  home: () => request<HomeStatus>('GET', '/api/home'),
  setHome: (enabled: boolean) => request<HomeStatus>('PUT', '/api/home', { enabled }),
  homeToken: () => request<{ token: string }>('POST', '/api/home/token'),
  setHush: (id: string, hush: Hush) => request<Device>('PATCH', `/api/devices/${encodeURIComponent(id)}`, { hush }),
  setMP3: (id: string, mp3: boolean) => request<Device>('PATCH', `/api/devices/${encodeURIComponent(id)}`, { mp3 }),
  setRoutePin: (id: string, route_pin: RoutePin) => request<Device>('PATCH', `/api/devices/${encodeURIComponent(id)}`, { route_pin }),
  play: (id: string, what: Sendable, signal?: AbortSignal) => request<TakeoverRun & { took?: string }>('POST', `/api/devices/${encodeURIComponent(id)}/play`, what, signal),
  queueSong: (id: string, what: Single, where: 'next' | 'last', signal?: AbortSignal) => request<{ queued?: boolean }>('POST', `/api/devices/${encodeURIComponent(id)}/play`, { ...what, [where]: true }, signal),
  playing: () => request<Playing>('GET', '/api/playing'),
  setPlaying: (p: Partial<Playing>) => request<Playing>('PUT', '/api/playing', p),
  voiceFormat: () => request<VoiceFormatPrefs>('GET', '/api/voice-format'),
  setVoiceFormat: (p: { mode?: VoiceFormatMode; order?: VoiceFormatKind[] }) => request<VoiceFormatPrefs>('PUT', '/api/voice-format', p),
  listening: () => request<Listening>('GET', '/api/listening'),
  setListening: (p: Partial<Omit<Listening, 'clock'>>) => request<Listening>('PUT', '/api/listening', p),
  me: () => request<{ name: string }>('GET', '/api/me'),
  rename: (name: string) => request<{ name: string }>('PUT', '/api/me', { name }),
  favorites: (from = 0, source = '', limit = 0) => request<{ tracks: Track[] | null; entries?: ListEntry[]; total: number; sources?: PlaylistSource[]; unavailable?: PlaylistSource[] | null }>('GET', `/api/library/favorites?from=${from}&source=${encodeURIComponent(source)}${limit ? `&limit=${limit}` : ''}`),
  playlists: (source?: string) => request<{ playlists: ListInfo[]; sources?: PlaylistSource[]; unavailable?: PlaylistSource[] | null; linked?: boolean; home?: ListsHome['home']; writable?: boolean }>('GET', `/api/library/playlists${source ? `?source=${encodeURIComponent(source)}` : ''}`),
  playlist: (guid: string) => request<{ name: string; coverId?: string; local: boolean; from?: string; tracks: Track[]; entries: ListEntry[]; total: number; random_excluded: boolean; listening: PlaylistListening; resume?: PlaylistResume | null; read_only?: boolean; can_manage?: boolean; managers?: ListManager[] }>('GET', `/api/library/playlists/${encodeURIComponent(guid)}`),
  setPlaylistListening: (id: string, rules: PlaylistListening) => request<PlaylistListening>('PUT', `/api/lists/${encodeURIComponent(id)}/listening`, rules),
  setRandomExcluded: (id: string, exclude: boolean) => request<{ random_excluded: boolean }>('PUT', `/api/lists/${encodeURIComponent(id)}/random-exclusion`, { exclude }),
  listCovers: () => request<{ ids: string[] }>('GET', '/api/lists/covers'),
  listCover: (id: string, file?: File) => request<void>(file ? 'PUT' : 'DELETE', `/api/lists/${encodeURIComponent(id)}/cover`, file),
  listDetail: (id: string) => request<{ list: ListInfo; entries: ListEntry[]; tracks: Track[]; summary: ListSummary; random_excluded: boolean; can_manage?: boolean; managers?: ListManager[] }>('GET', `/api/lists/${encodeURIComponent(id)}`),
  deleteList: (id: string) => request<void>('DELETE', `/api/lists/${encodeURIComponent(id)}`),
  importList: (name: string, items: { title: string; artist: string }[]) => request<{ list: ListInfo; added: number; cut: number; summary: ListSummary }>('POST', '/api/lists/import', { name, items }),
  neteaseLists: () => request<{ lists: ListInfo[]; linked: boolean }>('GET', '/api/lists/netease'),
  neteaseMine: () => request<{ lists: NeteaseMineList[] }>('GET', '/api/lists/netease/mine'),
  neteaseFollow: (what: { link: string } | { liked: true }) => request<ListInfo>('POST', '/api/lists/netease', what),
  listSync: (id: string) => request<ListInfo>('POST', `/api/lists/${encodeURIComponent(id)}/sync`),
  charts: () => request<{ platforms: ChartPlatform[] }>('GET', '/api/charts'),
  chartsOf: (platform: string) => request<{ charts: ChartView[] }>('GET', `/api/charts/${encodeURIComponent(platform)}`),
  chartSave: (platform: string, key: string, name = '') => request<{ list: ListInfo; added: number }>('POST', `/api/charts/${encodeURIComponent(platform)}/${encodeURIComponent(key)}/save`, { name }),
  hooks: () => request<{ hooks: Hook[]; events: HookEvent[]; results: HookResult[]; last: Record<string, HookResult>; header: string; fields: HookTemplateFields; json_fields: HookTemplateFields; json_template_bytes: number }>('GET', '/api/hooks'),
  saveHook: (h: HookConfig, id?: string) => request<Hook>(id ? 'PUT' : 'POST', id ? `/api/hooks/${encodeURIComponent(id)}` : '/api/hooks', h),
  hookPreview: (event: HookEvent, template: string, keyword: string, json: boolean, signal?: AbortSignal) =>
    request<{ text: string }>('POST', '/api/hooks/preview', { event, template, keyword, json }, signal),
  deleteHook: (id: string) => request<void>('DELETE', `/api/hooks/${encodeURIComponent(id)}`),
  hookSecret: (id: string) => request<Hook>('POST', `/api/hooks/${encodeURIComponent(id)}/secret`),
  tryHook: (id: string, event?: HookEvent) =>
    request<HookResult>('POST', `/api/hooks/${encodeURIComponent(id)}/try${event ? `?event=${encodeURIComponent(event)}` : ''}`),
  searchOnline: (q: string, page = 1) => request<{ songs: OnlineSong[]; sources: OnlineOutcome[]; page?: number; more?: boolean }>('GET', `/api/library/online?q=${encodeURIComponent(q)}&page=${page}`),
  onlineShelves: (kind: 'album' | 'artist', q: string, page = 1) => request<ShelfPage>('GET', `/api/library/online/${kind}s?q=${encodeURIComponent(q)}&page=${page}`),
  onlineArtistAlbums: (source: string, id: string, page = 1) => request<ShelfPage>('GET', `/api/library/online/artists/${encodeURIComponent(source)}/${encodeURIComponent(id)}/albums?page=${page}`),
  setMode: (id: string, mode: Mode) => request<Device>('PATCH', `/api/devices/${encodeURIComponent(id)}`, { mode }),
  setCoverAudioID: (id: string, cover_audio_id: string) => request<Device>('PATCH', `/api/devices/${encodeURIComponent(id)}`, { cover_audio_id }),
  logs: (params?: { level?: string; topic?: string; q?: string; limit?: number }) => {
    const sp = new URLSearchParams();
    if (params?.level) sp.set('level', params.level);
    if (params?.topic) sp.set('topic', params.topic);
    if (params?.q) sp.set('q', params.q);
    if (params?.limit) sp.set('limit', String(params.limit));
    return request<{ entries: LogEntry[]; topics: string[] }>('GET', `/api/logs${sp.size ? `?${sp}` : ''}`);
  },
  importConfig: (backup: unknown, dryRun = false, options?: ConfigImportOptions) =>
    request<ConfigImportReport>('POST', `/api/config/import${dryRun ? '?dry_run=1' : ''}`, options ? { backup, options } : backup),
  alarms: () => request<{ alarms: Alarm[]; years: number[]; calendar?: CalendarStatus }>('GET', '/api/alarms'),
  refreshCalendar: () => request<CalendarStatus>('POST', '/api/alarms/calendar/refresh'),
  createAlarm: (a: AlarmDraft) => request<Alarm>('POST', '/api/alarms', alarmDraft(a)),
  updateAlarm: (id: number, a: AlarmDraft) => request<Alarm>('PUT', `/api/alarms/${id}`, alarmDraft(a)),
  deleteAlarm: (id: number) => request<{ ok: boolean }>('DELETE', `/api/alarms/${id}`),
  previewAlarm: (p: { hour: number; minute: number; repeat_kind: AlarmRepeat; weekdays_mask: number }) =>
    request<{ items: AlarmPreviewItem[]; warning?: string }>('POST', '/api/alarms/preview', p),
  prepareAlarm: (p: { source_kind: AlarmSourceKind; source_ref: string }) =>
    request<{ ok: boolean; state: string; detail: string }>('POST', '/api/alarms/prepare', p),
  testAlarm: (id: number) => request<{ ok: boolean }>('POST', `/api/alarms/${id}/test`),
  stopAlarm: (id: number) => request<{ stopped: boolean }>('POST', `/api/alarms/${id}/stop`),
  snoozeAlarm: (id: number) => request<{ ok: boolean }>('POST', `/api/alarms/${id}/snooze`),
  stereoPairs: () => request<{ pairs: StereoPair[]; stream_ready: boolean }>('GET', '/api/stereo'),
  saveStereoPair: (draft: StereoPairDraft) => request<{ pair: StereoPair }>('POST', '/api/stereo', draft),
  deleteStereoPair: (id: string) => request<{ ok: boolean }>('DELETE', `/api/stereo/${encodeURIComponent(id)}`),
  testStereoPair: (req: { device_id: string; peer_device_id?: string; play_api: Exclude<StereoPlayAPI, ''>; source: 'stereo_tone' | 'library' }) =>
    request<TakeoverRun>('POST', '/api/stereo/test', req),
};

export function captchaURL(rev: number) {
  return `/api/xiaomi/password/captcha.png?rev=${rev}`;
}

export function qrImageURL(id: string, backup = false) {
  return `/api/xiaomi/qr.png?id=${encodeURIComponent(id)}${backup ? '&backup=1' : ''}`;
}
