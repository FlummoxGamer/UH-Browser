## v3.1.1 (Build 272)

### Critical Fix
- **No more black screen after searching or loading pages**: Fixed a display issue where searching or opening a webpage could leave the screen completely black even after the page finished loading. Pages now appear right away and stay visible reliably after searching, switching tabs, or leaving the address bar.

### Capture Studio Sci-Fi Glass Upgrade & Quick Sheet Rewrite
- **Adaptive Sci-Fi Glass across every screen**: Upgraded Capture Studio with glowing accent-matched glass cards, subtle top sheen, an animated live telemetry pulse ring, and matching sci-fi dialogs across Light, Dark, and AMOLED themes.
- **Rewritten Capture Quick Sheet**: Completely rebuilt the Capture bottom sheet with a live Start/Stop header, Smart Site Brain progress and next-step card, 1-tap Snapshot and Target Picker actions, quick Play & Copy cards for detected streams, Privacy Shield and Floating Live Pill toggles, and direct Export and Open Studio buttons.
- **Custom Capture Studio icons**: Added a brand-new set of custom icons across Capture Studio, the 3-dot menu, Settings, tabs, shields, export actions, and the expandable Floating Live Pill.
- **Faster Capture workflows**: Added 1-tap action buttons right inside the Smart Site Brain checklist, 1-tap Copy cURL, Play, and Filter Host chips on network cards, and a color-highlighted Code, Headers, and JSON viewer with line numbers and wrap toggle.
- **Capture Studio in Settings**: Added Capture Studio directly under **Settings > General** with a live status subtitle.

### Video Player & App Fixes
- **Working Fit / Fill / Stretch aspect modes**: Fixed fullscreen video aspect mode switching so Fit, Fill, and Stretch apply properly on web videos and stay in sync with the on-screen chip.
- **Playback speed preserved on pause**: Pausing and resuming a fullscreen video now remembers your chosen playback speed instead of resetting to 1x.
- **Smooth video scrubbing & subtitle handoff**: Dragging the seek bar in fullscreen or native UH Player now scrubs smoothly without stuttering, and opening a video in UH Player now passes along all detected subtitle tracks.
- **Smarter screen-awake & dark fallback protection**: Cleaned up screen-awake handling so the screen stays on only while watching video or reading, kept Smart Site Brain progress fresh on every update, and added a safety timer so dark mode never strands a page on a blank dark cover.
