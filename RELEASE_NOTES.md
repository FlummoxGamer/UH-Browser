## v3.1.11 (Build 282)

### Faster Video Startup & Fewer Verification Prompts
- **Instant Video Starts**: Removed heavy background page checks so videos start right away again without a 10+ second delay or extra stutter.
- **Smoother Searches & Checks**: Aligned browser details inside background scripts so searches and verification pages stop asking you to prove you're human as often, while keeping your privacy protections turned on.

### Redesigned Background Audio Mode
- **Compact In-Place Audio Player**: Turning on audio-only mode now swaps the video player slot for a clean, compact audio player with cover art, title, seek bar, play/pause, 10-second skips, mute, and a one-tap **Video** button. Scrolling away or switching tabs docks it cleanly at the bottom, and audio keeps playing smoothly when you switch tabs or lock your screen without popping open Picture-in-Picture.

### Adaptive Subtitles & Easier Timing Sync
- **Fits Portrait & Landscape**: The web subtitle sheet now opens as a bottom sheet in portrait and a clean side panel in landscape, fully matching your Light, Dark, or AMOLED theme.
- **Hold-to-Repeat Sync Bar**: Added a simpler timing delay bar with **-** and **+** buttons you can tap or hold, quick step sizes (50, 100, 250, 500 ms), live offset display, and one-tap **Reset**.
- **Lighter Custom Styles**: Subtitle styling is now much lighter so pages stay fast, with a simple per-site switch to turn overrides on or off whenever a player behaves unexpectedly.

### Universal Video & Audio Downloads
- **Built-In Quality Picker**: Tapping Download on the video toolbar now opens an adaptive quality picker with video resolutions, audio-only options, file format labels, size estimates, and a custom file name before queueing in the background.
- **Full Videos & Audio on More Sites**: Rebuilt downloading around a smarter built-in extractor that supports full-length videos and merges separate video and audio tracks cleanly on more popular video sites, while keeping a direct stream fallback if a site needs it.
- **Automatic Daily Updates**: Keeps its downloader rules fresh silently once a day in the background so downloads keep working when video sites change.

### Cleaner Fullscreen Aspect Switching
- **No More Darkening or Black Screens**: Simplified web fullscreen aspect switching to safe **Fit** and **Fill** modes and removed unstable **Stretch**, stopping the player screen from dimming or turning black when switching.
