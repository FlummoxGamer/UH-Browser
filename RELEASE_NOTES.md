## v3.1.0 (Build 271)

### Capture Studio Redesign & Smart Site Brain
- **Fresh frosted-glass look**: Rebuilt Capture Studio from the ground up with clean frosted cards that match your Light, Dark, and AMOLED themes, organized into 4 simple tabs: **Brain**, **Explorer**, **Network**, and **Lab**.
- **Smart Site Brain**: Automatically recognizes what kind of website you are visiting (streaming portals, multi-server hubs, download hosters, or web apps), detects video players, CDNs, mirrors, subtitles, and protections, and shows clearly what has been collected and what step to take next.
- **Toggleable Floating Live Pill**: A compact draggable pill shows live capture progress and your next step right over the page, with an easy ON/OFF switch inside Capture Studio.
- **In-App Data Explorer & Viewer**: Browse captured streams, subtitles, downloads, APIs, cookies, and pages by category, search across all captured data instantly, view formatted code and JSON right inside the app, and launch captured streams directly in UH Player.
- **Cleaner, Bloat-Free Exports**: Export to a clean zero-noise Summary, a single-file Full Report with numbered headers, a compact 6-file Smart ZIP (no more hundreds of scattered files), or Structured JSON — plus optional raw HAR and cURL files in an Advanced drawer, all saved neatly to `Downloads/UH/CaptureStudio/`.
- **Privacy Shield ON by default**: Automatically hides passwords, emails, personal login tokens, and account cookies during capture and export while keeping site playback and access headers intact.

### Fullscreen Video & Native UH Player
- **Enhanced Fullscreen Video Overlay**: Swipe the left edge for brightness, swipe the right edge for volume, double-tap edges to skip ±10 seconds, change playback speed (`0.5x`–`3x`), switch Fit/Fill/Stretch aspect modes, lock the screen, switch subtitles and audio tracks, jump into Picture-in-Picture, or share links.
- **Native UH Player Handoff**: Open playing videos or captured streams with one tap in the built-in native player with full HLS/DASH/MP4 playback, track switching, gestures, and Picture-in-Picture.
- **Smart Auto-Rotation & Manual Rotate**: Wide videos automatically rotate to landscape while vertical shorts stay in portrait, plus a manual Portrait/Landscape button right on the player.
- **More Video Options**: Customize Fullscreen Overlay, Auto-Rotate, Touch Gestures, Keep Screen Awake, and Default Aspect Mode in Settings > Video Options.

### Bug Fixes
- **True fullscreen video**: The status bar now hides properly in fullscreen video, pressing Back exits fullscreen instead of leaving the page, pull-to-refresh and toolbar gestures stay out of the way, and the screen stays awake while watching.
- **Installed web apps (PWAs) fullscreen**: Fullscreen videos inside installed web apps now hide system bars, auto-rotate, and exit cleanly on Back.
- **Cleaner Picture-in-Picture**: Videos inside modern custom players enter Picture-in-Picture more reliably without breaking the webpage layout.
- **No more duplicate tabs**: Opening items from History or Bookmarks now loads once cleanly instead of opening twice.
- **Reliable downloads & saved sessions**: Fixed a rare crash when clearing Private download notifications, fixed duplicate capture entries during heavy traffic, and made reopened Capture Studio sessions restore all page details cleanly.
