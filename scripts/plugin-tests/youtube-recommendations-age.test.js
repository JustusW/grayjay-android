// Checks that the bundled YouTube plugin gives the recommendations under the playing video both a
// view count and a date, for the signed-in (MWEB) and the signed-out (WEB) watch-next responses.
//
//   ./gradlew :app:patchBundledYoutubePlugin
//   node scripts/plugin-tests/youtube-recommendations-age.test.js [path/to/YoutubeScript.js]
//
// By default it tests the patched plugin the stable build bundles (patches/youtube-plugin applied to the
// submodule). Runs the plugin script in a plain node vm with the app's source.js; no network.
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
const fixtures = JSON.parse(fs.readFileSync(path.join(__dirname, 'youtube-watch-next-fixtures.json'), 'utf8'));

const quiet = () => {};
const ctx = {
    console: { log: quiet, clear: quiet, error: quiet, warn: quiet },
    bridge: { supportedFeatures: [], isLoggedIn: () => false, log: quiet, toast: quiet, buildPlatform: 'android' },
    http: {}, log: quiet, setTimeout, clearTimeout, URL, TextEncoder, TextDecoder,
};
ctx.globalThis = ctx;
vm.createContext(ctx);
vm.runInContext(fs.readFileSync(sourceJs, 'utf8'), ctx, { filename: 'source.js' });
vm.runInContext(fs.readFileSync(pluginJs, 'utf8') +
    '\n;globalThis.__recommendations = source.getContentRecommendations; config = { id: "test" };', ctx, { filename: 'YoutubeScript.js' });

const now = Date.now() / 1000;
const day = 24 * 60 * 60;
let failures = 0;
function check(name, condition, detail) {
    console.log(`${condition ? 'ok  ' : 'FAIL'} ${name}${condition ? '' : ' - ' + detail}`);
    if (!condition) failures++;
}

function recommend(initialData) {
    return ctx.__recommendations('https://www.youtube.com/watch?v=dQw4w9WgXcQ', initialData).results;
}

// Signed in: views from shortViewCountText, the age only in the end screen
{
    const videos = recommend(fixtures.mweb);
    check('mweb: videos parsed', videos.length === 2, `got ${videos.length}`);
    const ages = {};
    for (const item of fixtures.mweb.playerOverlays.playerOverlayRenderer.endScreen.watchNextEndScreenRenderer.results)
        ages[item.endScreenVideoRenderer.videoId] = item.endScreenVideoRenderer.publishedTimeText.runs[0].text;
    for (const video of videos) {
        check(`mweb ${video.id.value}: views`, video.viewCount > 0, `viewCount ${video.viewCount}`);
        const m = /^(\d+) (day|week|month|year)s? ago$/.exec(ages[video.id.value]);
        const expectedDays = m ? Number(m[1]) * { day: 1, week: 7, month: 30, year: 365 }[m[2]] : NaN;
        const days = (now - video.datetime) / day;
        check(`mweb ${video.id.value}: date from end screen ("${ages[video.id.value]}")`,
            video.datetime > 0 && Math.abs(days - expectedDays) < 1, `datetime ${video.datetime} (${days.toFixed(1)} days, expected ${expectedDays})`);
    }
}

// Signed out: lockups with ("5.8M" + play icon, "2y ago") in the second metadata row
{
    const videos = recommend(fixtures.web);
    check('web: videos parsed', videos.length === 2, `got ${videos.length}`);
    for (const video of videos) {
        check(`web ${video.id.value}: views from the play-icon part`, video.viewCount >= 1000, `viewCount ${video.viewCount}`);
        check(`web ${video.id.value}: date`, video.datetime > 0 && video.datetime < now, `datetime ${video.datetime}`);
    }
}

// A video with a date of its own keeps it; one the end screen does not list stays without a date
{
    const data = JSON.parse(JSON.stringify(fixtures.mweb));
    const results = data.playerOverlays.playerOverlayRenderer.endScreen.watchNextEndScreenRenderer.results;
    const kept = results[0].endScreenVideoRenderer.videoId;
    results.splice(1);
    const own = data.contents.singleColumnWatchNextResults.results.results.contents[0].itemSectionRenderer.contents[0].videoWithContextRenderer;
    own.publishedTimeText = { runs: [{ text: '3 hours ago' }] };
    const videos = recommend(data);
    const first = videos.find(v => v.id.value === kept), second = videos.find(v => v.id.value !== kept);
    check('own date wins over the end screen', Math.abs((now - first.datetime) / 3600 - 3) < 0.1, `datetime ${first.datetime}`);
    check('not in the end screen: no date', second.datetime === 0, `datetime ${second.datetime}`);
}

console.log(failures ? `${failures} failed` : 'all passed');
process.exit(failures ? 1 : 0);
