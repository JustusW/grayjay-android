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
| 0001-futo-published-383.patch | FUTO's published 383: the script byte for byte from https://plugins.grayjay.app/Youtube/YoutubeScript.101edcce0136472f327424bada55f64584f1dde67c7d2d75e84313d7350afa95.js (sha256 101edcce…, the scriptUrl of the published YoutubeConfig.json, Last-Modified 09 Dec 2026, downloaded 18 Dec 2026). No git ref of FUTO's plugin repo has it. Config: version 383 and its changelog; scriptUrl/iconUrl/signature stay in the repo form (unsigned) |
| 0002-recommendations-age.patch | Recommendations under the playing video: a missing date is filled from the same /next response's end screen (signed in, MWEB has no publishedTimeText); views behind the play icon in a lockup's second row (signed out) |
| 0003-bundle-as-384.patch | Version 384, so the bundled plugin replaces FUTO's 383 that installed apps auto-updated to (the app reinstalls an embedded plugin only when it is newer). A FUTO release above 384 replaces it again |

The build fails when the submodule's files are not the expected base, when a patch
does not apply, or when the result is not the expected file (`patches.json` holds
the sha256 of base and result). To move to a newer FUTO version: rebuild the
patches against it (0001 may then be dropped) and update `patches.json`.

The patches carry CRLF lines like the plugin's files; `.gitattributes` keeps them
byte for byte (`-text`).

Test: `node scripts/plugin-tests/youtube-recommendations-age.test.js` runs the
patched script (after `./gradlew :app:patchBundledYoutubePlugin`) against captured
watch-next responses.
