## v3.1.13 (Build 284)

### Reliable Built-in Media Engine & Unified Downloads
- **Self-Updating Media Engine**: Upgraded our built-in media downloader so popular video sites download cleanly after stream detection instead of failing when started, and show real language and format details instead of generic "Audio 1 / Audio 2" labels. A new **Media Engine** section in Download Settings lets it update automatically or on demand without waiting for a full app update.
- **One Smooth Download Sheet Everywhere**: Sites using embedded or streaming players now switch automatically into the same unified download sheet without extra manual switch prompts.
- **Real Audio-Only Downloads**: Saving audio only from streaming and embedded sites now saves clean **M4A** or **Opus** audio files instead of low-quality video.

### Fixed Background Audio Mode & Swipeable Paused Notification
- **Exact Overlay Fit & Clean Player Hiding**: Fixed the Background Audio dark overlay so it matches the exact video frame size and cleanly hides site player buttons inside the frame instead of spilling outside.
- **Keeps Playing When Minimized**: Leaving the app or switching tabs during Background Audio Mode no longer pauses your audio or clears your media notification, and requesting lower video quality while listening now works smoothly to save data.
- **Instant Notification Dismiss on Pause**: Pausing playback now lets you swipe the media notification away right away instead of keeping it stuck.

### Notch-Aware Fullscreen Quick Strip & Wide Subtitle Panel
- **Auto-Flip Around Camera Notches**: When the camera cutout sits on the right side in fullscreen landscape, the Quick Strip handle, bar, and unlock button now move cleanly to the left side so nothing floats next to the notch.
- **Natural Site Hold Gestures**: Removed the extra webpage hold-for-2x-speed gesture so each site's own hold gesture works normally, while keeping speed controls right in the Quick Strip (hold-for-2x remains available in UH Native Player).
- **Spacious Two-Column Landscape Subtitles**: Redesigned the fullscreen landscape subtitle popup into a wide side-by-side panel with **Tracks** on the left and **Style** or **Timing Sync** on the right so controls fit comfortably with minimal scrolling.
- **Accurate Subtitle Tracks & Wider Custom Styling**: Fixed subtitle menus that only showed on/off or snapped back after selecting a track, and expanded custom caption styling so it applies cleanly across more embedded players.

### Reliable Update Prompt After Splash
- **Always Prompts Once When Ready**: Fixed cases where the update bottom sheet stayed hidden even when an update badge was showing—now it reliably appears once per launch right after the splash screen closes.
