# Patched YouTube plugin (stable build)

The stable build bundles the YouTube plugin from the submodule
`app/src/stable/assets/sources/youtube`, which stays at FUTO's pinned commit
(f6146210, version 379). The Gradle task `patchBundledYoutubePlugin`
(app/build.gradle) copies its `YoutubeScript.js` and `YoutubeConfig.json`, applies
the patches here in name order with `git apply`, and puts the result into the
stable variants' assets, where it replaces the two files from the submodule. The
submodule's working tree is not touched.

| Patch | What |
|---|---|
| 0001-futo-published-384.patch | FUTO's published 384: the script byte for byte from https://plugins.grayjay.app/Youtube/YoutubeScript.dd0ab098b4647123e1e930eff18c9d62e36b125645179d74dcf40bf4aa064859.js (sha256 dd0ab098…, the scriptUrl of the published YoutubeConfig.json, Last-Modified 22 Dec 2026, downloaded 24 Dec 2026), which is the YoutubeScript.js of FUTO's git commit 8ddf4479 (master, 22 Dec 2026). Both files are 8ddf4479's; the config is its repo form (scriptUrl/iconUrl/signature unsigned), the published one differs only there |
| 0002-recommendations-age.patch | Recommendations under the playing video: a missing date is filled from the same /next response's end screen (signed in, MWEB has no publishedTimeText); views behind the play icon in a lockup's second row (signed out). FUTO's 384 has neither |
| 0003-bundle-as-385.patch | Version 385, so the bundled plugin replaces the fork's earlier 384 (FUTO's 383 + 0002) and FUTO's 384 (the app reinstalls an embedded plugin only when it is newer, and auto-updates only to a higher published version). FUTO's 385 does not replace it; a FUTO release above 385 does |
| 0004-peek-skips-only-shorts.patch | FUTO's 384 meant peekChannelContents (channel RSS) to skip shorts, but `if(videoUrl.indexOf("/shorts/"))` is true for every entry, so it returned no videos (empty channels and subscriptions with "Only Use Channel RSS Feeds", nothing new with the app's peek setting). Skips only links with /shorts/ |

The build fails when the submodule's files are not the expected base, when a patch
does not apply, or when the result is not the expected file (`patches.json` holds
the sha256 of base and result). To move to a newer FUTO version: rebuild the
patches against it (0001 may then be dropped) and update `patches.json`. Watch
for FUTO publishing the version 0003 labels (now 385): phones on the fork do not
get that one, so rebuild on it and label one higher.

The patches carry CRLF lines like the plugin's files; `.gitattributes` keeps them
byte for byte (`-text`).

Test: `node scripts/plugin-tests/youtube-recommendations-age.test.js` runs the
patched script (after `./gradlew :app:patchBundledYoutubePlugin`) against captured
watch-next responses; `node scripts/plugin-tests/youtube-peek-shorts.test.js` runs
its peekChannelContents against a stubbed channel feed.
