# Phone Link

A small Android app that rings an alarm, shows notifications and plays voice notes on one phone, on command from its owner's assistant.

- `app/`: Kotlin Android app. Receives signed commands over Firebase Cloud Messaging.
- `worker/`: Cloudflare Worker that signs and sends commands. Keys are Worker secrets and GitHub secrets, never files in this repo.
- The app only accepts commands signed with a shared key (HMAC-SHA256), unexpired and not replayed.
- It collects no data. No camera, microphone, location, contacts, messages or files.
