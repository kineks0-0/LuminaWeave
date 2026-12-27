type Channel = 'bgm' | 'ambient'
type Track = {title?: string, url: string}
type Settings = {enabled:boolean, muted:boolean, volume:number, mode:'repeat_one'|'repeat_all'|'shuffle'|'play_one_and_stop'}

export function createAudio() {
    function track({title, url}: Track) {
        return {title: title || url.split('/').at(-1)?.split('.')[0] || url, url}
    }
    function channel(mode: Settings['mode']) {
        const settings: Settings = {enabled:true, muted:false, volume:50, mode}
        const list: Required<Track>[] = []
        let src = ''
        let player: HTMLAudioElement | undefined
        function play(input: Track) {
            const next = track(input)
            const existing = list.find(row => row.url === next.url || row.title === next.title)
            if (existing) Object.assign(existing, next)
            else list.push(next)
            if (typeof Audio === 'undefined') throw Error('音频播放需要网页环境')
            if (!player) {
                player = new Audio()
                player.onended = () => {
                    if (!list.length || settings.mode === 'play_one_and_stop') return
                    const index = list.findIndex(row => row.url === src)
                    const i = settings.mode === 'shuffle' ? Math.floor(Math.random() * list.length)
                        : settings.mode === 'repeat_one' ? Math.max(0,index) : (index+1) % list.length
                    play(list[i])
                }
            }
            player.src = src = next.url
            configure({})
            if (settings.enabled) player.play().catch(e => console.error('lumina:event-error:音频播放失败 · ' + e.name))
        }
        function configure(patch: Partial<Settings>) {
            Object.assign(settings, patch)
            settings.volume = Math.max(0, Math.min(100, settings.volume))
            if (player) {
                player.muted = settings.muted
                player.volume = settings.volume / 100
                if (!settings.enabled) player.pause()
            }
        }
        function current() {
            return {src, title:list.find(row => row.url === src)?.title ?? '', playing:!!player && !player.paused,
                progress:player && player.duration ? player.currentTime / player.duration : 0}
        }
        return {play, pause:() => player?.pause(), list, settings, configure, current}
    }
    const channels = {bgm:channel('repeat_all'), ambient:channel('play_one_and_stop')}
    if (window.document) window.addEventListener('pagehide', () => {
        for (const c of Object.values(channels)) c.pause()
    }, {once:true})
    return {
        playAudio:(type:Channel, input:Track) => channels[type].play(input),
        pauseAudio:(type:Channel) => channels[type].pause(),
        getAudioList:(type:Channel) => channels[type].list.map(track),
        replaceAudioList(type:Channel, rows:Track[]) {
            const list = channels[type].list
            list.splice(0,list.length,...rows.map(track))
        },
        appendAudioList(type:Channel, rows:Track[]) { channels[type].list.push(...rows.map(track)) },
        getAudioSettings:(type:Channel) => ({...channels[type].settings}),
        setAudioSettings:(type:Channel, patch:Partial<Settings>) => channels[type].configure(patch),
        getCurrentAudio:(type:Channel) => channels[type].current()
    }
}
