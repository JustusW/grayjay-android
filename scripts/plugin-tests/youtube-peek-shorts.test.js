// Checks that the bundled YouTube plugin's peekChannelContents (channel RSS feed) keeps the channel's
// videos and skips only its shorts. FUTO's 384 skipped every entry (if(url.indexOf("/shorts/"))).
//
//   ./gradlew :app:patchBundledYoutubePlugin
//   node scripts/plugin-tests/youtube-peek-shorts.test.js [path/to/YoutubeScript.js]
//
// Runs the plugin script in a plain node vm with the app's source.js; http.GET and the app's DOMParser
// package are stubbed with a feed in the shape of PackageDOMParser's toNodeTreeJson; no network.
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const root = path.resolve(__dirname, '..', '..');
const sourceJs = path.join(root, 'app/src/main/assets/scripts/source.js');
const pluginJs = process.argv[2] ?? path.join(root, 'app/build/generated/patchedPlugins/stable/sources/youtube/YoutubeScript.js');
if (!fs.existsSync(pluginJs)) {
    console.error(`${pluginJs} not found: run ./gradlew :app:patchBundledYoutubePlugin first, or pass a script`);
    process.exit(2);
}

const node = (name, { value = '', attributes = {}, children = [] } = {}) => ({ name, value, attributes, children });
const entry = (id, href, published, updated) => node('entry', { children: [
    node('yt:videoid', { value: id }),
    node('link', { attributes: { rel: 'alternate', href } }),
    node('published', { value: published }),
    node('updated', { value: updated }),
    node('media:group', { children: [
        node('media:title', { value: 'Title ' + id }),
        node('media:thumbnail', { attributes: { url: `https://i.ytimg.com/vi/${id}/hqdefault.jpg` } }),
        node('media:community', { children: [node('media:statistics', { attributes: { views: '1234' } })] }),
    ] }),
] });
const feed = node('feed', { children: [
    node('author', { children: [node('name', { value: 'Channel' }), node('uri', { value: 'https://www.youtube.com/channel/UCtest' })] }),
    entry('video00001', 'https://www.youtube.com/watch?v=video00001', '2026-12-20T10:00:00+00:00', '2026-12-23T10:00:00+00:00'),
    entry('short00001', 'https://www.youtube.com/shorts/short00001', '2026-12-21T10:00:00+00:00', '2026-12-23T11:00:00+00:00'),
    entry('video00002', 'https://www.youtube.com/watch?v=video00002', '2026-12-19T10:00:00+00:00', '2026-12-23T12:00:00+00:00'),
] });

const quiet = () => {};
const requested = [];
const ctx = {
    console: { log: quiet, clear: quiet, error: quiet, warn: quiet },
    bridge: { supportedFeatures: [], isLoggedIn: () => false, log: quiet, toast: quiet, buildPlatform: 'android' },
    http: { GET: (url) => { requested.push(url); return { isOk: true, code: 200, body: '<feed/>' }; } },
    domParser: { parseFromString: () => ({ querySelector: (q) => q === 'feed' ? { toNodeTreeJson: () => JSON.stringify(feed) } : null }) },
    log: quiet, setTimeout, clearTimeout, URL, TextEncoder, TextDecoder,
};
ctx.globalThis = ctx;
vm.createContext(ctx);
vm.runInContext(fs.readFileSync(sourceJs, 'utf8'), ctx, { filename: 'source.js' });
vm.runInContext(fs.readFileSync(pluginJs, 'utf8') +
    '\n;globalThis.__peek = source.peekChannelContents; globalThis.__videos = Type.Feed.Videos; config = { id: "test" };', ctx, { filename: 'YoutubeScript.js' });

let failures = 0;
function check(name, condition, detail) {
    console.log(`${condition ? 'ok  ' : 'FAIL'} ${name}${condition ? '' : ' - ' + detail}`);
    if (!condition) failures++;
}

const videos = ctx.__peek('https://www.youtube.com/channel/UCtest', ctx.__videos, false);
const ids = videos.map(v => v.id.value);
check('feed requested', requested.length === 1 && requested[0].endsWith('channel_id=UCtest'), `requested ${JSON.stringify(requested)}`);
check('both videos kept', ids.length === 2 && ids[0] === 'video00001' && ids[1] === 'video00002', `got ${JSON.stringify(ids)}`);
check('short skipped', !ids.includes('short00001'), `got ${JSON.stringify(ids)}`);
const first = videos.find(v => v.id.value === 'video00001');
check('date is "published", not "updated"', first?.datetime === Date.parse('2026-12-20T10:00:00Z') / 1000, `datetime ${first?.datetime}`);

console.log(failures ? `${failures} failed` : 'all passed');
process.exit(failures ? 1 : 0);
