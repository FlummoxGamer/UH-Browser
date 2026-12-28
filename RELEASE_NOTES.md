## v3.1.12 (Build 283)

### More Reliable Video & Audio Downloads
- **Upgraded 3-Tier Downloader**: Replaced the old broken video downloader with a modern layered setup that handles popular video sites smoothly without extra heavy helper tools, falls back automatically to a second extractor across hundreds of other sites, and switches to direct stream downloads automatically after a 12-second limit so downloads never get stuck spinning forever.
- **All Audio Languages Saved by Default**: When a video has multiple audio languages, downloads now save every language track together inside one MKV file by default so you can switch languages offline anytime. You can also pick just one language or save an audio-only file whenever you want.
- **Accurate File Sizes Before You Download**: The download picker now shows real file sizes when known and bitrate-based estimates (`~MB`) for streaming videos before you start.
- **Fixed Audio-Only & Stream Downloads**: Audio-only downloads now save clean audio files instead of low-resolution video, and low-quality video streams are no longer mislabeled as audio.

### Better Fullscreen Fit/Fill & Pinch Controls
- **Fill Now Works on Fixed-Size Players**: Fixed fullscreen **Fill** staying stuck on **Fit** on video sites that lock the video box to fixed pixel dimensions.
- **No More Accidental Exits or Stuck Dark Screens**: Two-finger pinch gestures are now caught right as the second finger touches down so pinching between **Fit** and **Fill** stops exiting fullscreen or dimming the video behind stuck overlays.

### Minimalist Dark-Scrim Audio Mode
- **Cleaner Audio-Only Overlay**: Redesigned Background Audio Mode with a clean dark overlay directly over the video slot showing just an audio icon, the title, **Play/Pause**, and **Switch to Video**. It hides video frame rendering, keeps audio playing across tabs and screen lock, pauses auto-PiP, and asks supported players for lower video quality while listening to help save data.

### Floating Landscape Subtitles & Smarter Track Lists
- **Clean Rounded Card in Landscape**: The subtitle popup in landscape now floats slightly off the right edge with margins so all four rounded corners appear cleanly instead of looking cropped against the screen edge.
- **Real Caption Tracks on More Sites**: Expanded subtitle detection beyond basic HTML5 tracks so caption languages load and switch reliably across more popular video players, along with lighter styling support for additional custom caption overlays.
