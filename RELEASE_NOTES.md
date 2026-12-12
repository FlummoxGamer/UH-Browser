## v3.0.0 (Build 270)

### Bug Fixes
- **Fixed Stable launch crash**: Fixed a startup issue that caused Stable release builds to close immediately on launch.
- **Stronger startup recovery**: If the browser engine ever runs into a problem while starting up, UH Browser now falls back safely or opens Recovery Mode cleanly instead of getting stuck in a crash loop.
- **Cleaner alert icons**: Diagnostic and script notifications now use clean monochrome icons that match Android's status bar style.

### Performance & Stability
- **Smoother background handling**: Moving post-update cleanup and background tasks off the main thread keeps the app feeling snappy and avoids freezes on slower storage.
- **Better task cancellation & smoother lists**: Background tasks now stop cleanly as soon as you leave a screen, and scrolling through long history and Capture Studio lists stays smooth without hiccups.
