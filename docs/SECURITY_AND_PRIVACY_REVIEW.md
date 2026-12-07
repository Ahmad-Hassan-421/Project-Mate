# Security and privacy review

Phase 0 found a plaintext fallback on Keystore failure and an unbounded public connector response read. Scheduled authorization and workflow replay, Quiet Guard caller identity and backup replacement are also tracked in the [issue matrix](ISSUE_RESOLUTION_MATRIX.md).

Protected-app policy, opt-in networking, Privacy Mode, Room migrations, and AES-GCM Brain Backup already exist. Their relevant behavior must be regression tested as each phase modifies adjacent code. No credential was read from runtime storage or transmitted during the baseline audit.

Phase 2 persists a dispatch claim before WhatsApp Send, WhatsApp call, or a notification reply is requested. A recovered claim with incomplete evidence blocks replay. The ledger contains local correlation IDs, channel, outcome and timestamps. The tests use isolated databases, and real device validation remains pending.

## Connector protections

- Mate validates policy before DNS and checks it again before writing a request. LAN and external sockets bind to a vetted address. External connectors use an exact allowlisted HTTPS origin and the platform TLS trust and hostname checks. Redirects, unsupported ports, mismatched DNS addresses and ambiguous response framing are rejected. [Android TLS parameters](https://developer.android.com/reference/javax/net/ssl/SSLParameters)
- Request, response and header limits bound parsing. The default budget permits 60 requests a minute and four concurrent operations. A read may opt into a single retry for a connection failure or timeout. Policy changes cancel pending work and close active sockets. Data already transmitted cannot be recalled.
- The LAN API key is sealed with Android Keystore-backed AES-GCM and bound to the saved HTTPS origin. Legacy plaintext fallback values are removed and require re-entry. Encrypted values retain their existing Keystore association. Credential storage and the old preferences file are excluded from Android backup and transfer. [Android Keystore](https://developer.android.com/privacy-and-security/keystore) · [Android backup rules](https://developer.android.com/identity/data/autobackup)
- Auton interprets locally first. The optional Gemini Brain path requests a proposal from the exact Gemini HTTPS origin only under consent and current network policy. It sends restricted command vocabulary and opaque references. Contacts, quoted literals, time values, conversation history and device observations stay on the device. The existing explicit Ask cloud AI command remains an informational LAN connector path.
- Gemini responses are validated before the user sees a local review. Only registered, supported commands with verified structure can be staged. Pending review is session-bound and expires. Confirmation then invokes the ordinary execution and approval paths. The Gemini API key has its own Keystore alias. Operational records use metadata and omit request bodies and credentials.

## Quiet Guard

Quiet Guard uses full phone numbers and exact displayed identities backed by a unique matching contact. Notification and screen controls recheck the active call before requesting a decline. Ambiguous identities remain untouched. WhatsApp notices, SMS notices, ringer changes and Do Not Disturb changes are independent opt-ins. Optional notices and new call records are suppressed in Privacy Mode. The audio restoration state is local and excluded from backup.

## Mission edits and stored data

Editing an eligible mission replaces its workflow in one Room transaction, expires the old workflow's pending approvals and retains the old workflow and dispatch evidence. Active, approved or previously dispatched workflows cannot be edited. The scheduler replaces the Android alarm after commit. A stale alarm consults the saved trigger, and startup reconciles the committed schedule if the process stopped before rearming.

The shared history panel searches only information visible under the current privacy setting. Running exchanges and those awaiting input or approval are protected from history deletion. Clearing audit rows removes their undo records and preserves the separate external dispatch ledger. Indexed memory, phrase mappings, aliases, trust rules, and Quiet Guard rules and activity have scoped controls.

## Brain Backup

- Mate bounds the encrypted input before key derivation. AES-256-GCM authenticates the envelope, and strict parsing checks the authenticated UTF-8 payload, format and database versions, expected fields, counts, and field types. New envelopes use a random salt and nonce with PBKDF2-HMAC-SHA256 at 600,000 iterations. Version 1 retains its read-only compatibility path. OWASP’s password-storage work factor informed the v2 key derivation choice. [OWASP PBKDF2 guidance](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html#pbkdf2)
- Restore previews show how many records per group will be removed and added. Restricted groups require an additional explicit confirmation. Restored trust rules and Quiet Guard entries start disabled, and standing missions start paused. Device permissions, scheduled automation, and API credentials are outside the portable backup format.
- Selected Room rows and a pending app-nickname replacement commit in one database transaction. Mate applies nicknames to preferences after commit and can recover the pending write on startup. If nicknames changed separately, Mate retains the pending entry so the user can retry or discard it. The backup excludes credential stores and external dispatch records.
- Cross-device synchronization and remote compute are planned features. The current bindings report unavailable and supply no network implementation.
