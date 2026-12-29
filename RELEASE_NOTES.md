## v3.1.15 (Build 286)

### Faster & More Reliable Media Downloads
- **Instant Stream Picker on Streaming Sites**: Video download options now load right away alongside online stream checks on anime, movie, and embed websites instead of waiting several seconds to time out first.
- **Stronger Backup Engine for Failing Downloads**: When the primary engine hits expired or blocked links or misses a security helper, UH now switches promptly to our built-in backup engine so video and audio downloads finish cleanly instead of failing partway through.
- **Real Resumable Retries**: Retrying or resuming interrupted video and audio downloads now keeps every byte already saved in temporary checkpoints instead of jumping back to 0%.

### Accurate Titles, Clean Formats & Smarter Link Probing
- **No More Old Video Titles or Mixed-Up Streams**: Switching episodes or videos on the same website updates the download title right away and keeps each episode's detected video and audio streams separated cleanly.
- **Clean Format Container Picking**: Single direct video files stay cleanly in their native format instead of accidentally saving as an MKV file.
- **Better Embedded Link Grabbing**: Pasting links in **Media Downloader** now also checks active captured streams and embedded player frames when scanning a webpage for videos, audio, images, or files.
