# PhoneDive — Copyright, License & Notices

**PhoneDive**
Copyright (C) 2026 **Omar Altamimi (عمر التميمي)** — [omartamimi.com](https://omartamimi.com) · [@omartamimi.ai](https://instagram.com/omartamimi.ai)
Official Repository: [https://github.com/tamtom/phonedive](https://github.com/tamtom/phonedive)

PhoneDive is licensed under the **GNU General Public License v3.0 (GPL-3.0)** with **Section 7(b) Attribution Terms** (see [LICENSE](LICENSE)). Anyone using, modifying, or redistributing this code or compiled builds **must**:
1. Credit **Omar Altamimi** ([omartamimi.com](https://omartamimi.com)) and link to **[https://github.com/tamtom/phonedive](https://github.com/tamtom/phonedive)**.
2. Keep the in-app **About** screen attribution intact in any redistributed app build.
3. Release any distributed derivative works under **GNU GPLv3** with complete corresponding source code.

---

## Upstream & Third-Party Notices

PhoneDive's code was written for this project. Open-source projects that shaped its design:

- [Freefall](https://github.com/walidboulanouar/freefall) (MIT): the line-command grammar that runs each line as it streams, instant commands that need no model, and the 0–1000 coordinate grid for DeepSeek.
- [Joyride](https://github.com/fundotinc/joyride) (MIT): an Android accessibility service that drives the phone for a voice agent.
- [Mobile Dive](https://github.com/PallavAg/mobile-dive) & [skydive-ios](https://github.com/JuanQuenga/skydive-ios) (Apache-2.0): the optional Skydive WebRTC provider integration (ChatGPT OAuth PKCE flow, desktop-to-phone action translation, ScreenCaptureKit custom audio device, session guards, the quiet session limit, and pairing on iOS 27 without a code).

Bundled models & SDKs:

- [Silero VAD](https://github.com/snakers4/silero-vad) (MIT): `assets/vad/silero_vad.onnx` finds speech in the microphone audio on the phone.
- [openWakeWord](https://github.com/dscripka/openWakeWord): `assets/wakeword/` holds the "Hey Jarvis" wake word models.
- [WebRTC](https://webrtc.org/) (BSD-3-Clause, via `stasel/WebRTC` on iOS and `io.getstream:stream-webrtc-android` on Android): peer connection transport for the optional Skydive provider.
