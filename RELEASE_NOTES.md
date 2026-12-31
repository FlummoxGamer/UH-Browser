## v3.1.19 (Build 290)

### Search & Browsing Reliability
- **Inline Error Pages Instead of Bouncing Back**: When a website cannot be reached, UH now shows a clean, theme-matching error page directly on that address with one-tap **Try Again**, **Switch to OS DNS**, **Continue to HTTP**, and **Go Back** buttons—never jumping back to search results or the previous page.
- **Smarter Encrypted DNS & Automatic Network Fallback**: Encrypted DNS now tests direct server IP addresses in parallel and falls back cleanly to your device's regular network DNS if encrypted resolvers are blocked.
- **No More Black Screens on Load or Tab Switch**: UH smoothly holds your Home screen or previous tab preview until the destination webpage draws its very first real frame, removing sudden black flashes on slow connections.
- **Smarter Address Bar & Instant Suggestions**: Typing in the address bar responds smoothly, distinguishes real web addresses (including ports, local hosts, and numeric internet addresses) from dotted terms like `v1.2`, `3.14`, `e.g.`, or `notes.txt`, clearly labels **Visit address** vs **Search**, and shows matching Bookmarks alongside History and live search suggestions.
- **Consistent Browser Identity & Uninterrupted Browsing**: Kept browser identity uniform across every webpage layer and exempted login, redirect, and verification clearance steps from short-hop cleanup so human checks stop re-appearing mid-session.

### System Updates
- **Reliable Update Sheet on App Launch**: Fixed the update bottom sheet missing launches when a check resolves right after startup, added backup download mirrors plus an encrypted browser-network fallback when your device network blocks update checks, and ensured the auto-check on launch setting is strictly respected.
