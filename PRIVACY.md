# Privacy Policy — Naru (`io.github.nowwcastle.naru`)

Effective date: 2027-01-02

---

## 한국어 (Korean)

### 1. 개발자 서버 없음 (Zero Developer Server)
**나루(Naru)**는 개발자가 운영하는 별도 서버, 데이터베이스, 수집 API를 두지 않습니다. 앱에서 수집되는 모든 데이터(앱 알림, 선택적 SMS, 사용자가 선택한 SAF 녹음 파일)는 오직 기기 내부의 비공개 저장소(`MODE_PRIVATE`)에 임시 보관된 뒤, **사용자가 직접 연결한 본인의 Google Drive(`Naru_Archive/`), Microsoft OneDrive(앱 폴더), HTTPS NAS/WebDAV 서버 또는 사용자가 직접 입력한 웹훅 URL**로만 전송됩니다.

### 2. 수집·처리하는 데이터
- **앱 알림 (`NotificationListenerService`)**: 사용자가 허용한 앱의 알림 제목, 본문, 발신자, 채널 ID, 시각. (제외 앱 필터 및 `ignore` 규칙 적용 가능)
- **SMS (`RECEIVE_SMS`, `full` 배포판 전용 선택 기능)**: 사용자가 허용하고 켠 경우 수신 문자의 발신자·본문·시각. Google Play용 `core` 배포판에는 `RECEIVE_SMS` 권한이 포함되지 않습니다.
- **오디오 녹음 파일 (SAF, 기본 OFF)**: 사용자가 `ACTION_OPEN_DOCUMENT_TREE`로 직접 지정한 폴더 내 신규 파일만 단방향 업로드합니다. `MANAGE_EXTERNAL_STORAGE` 권한을 사용하지 않습니다.
- **클라우드 계정 정보**: 연결 상태 표시를 위해 기기 내에만 표시·저장합니다. (Google/Microsoft OAuth 토큰 및 WebDAV 인증 정보는 기기 내 비공개 저장소에만 보관되며 외부 전송·내보내기에서 제외됩니다.)

### 3. Google API 권한 (`drive.file`) 사용 범위
나루는 최소 권한 원칙에 따라 비민감 스코프인 **`https://www.googleapis.com/auth/drive.file`**만 요청합니다.
- 나루가 직접 생성한 **`Naru_Archive/`** 폴더 및 그 안의 파일에만 접근합니다.
- 사용자의 다른 Google Drive 파일, 문서, 사진에는 접근하거나 읽거나 삭제하지 않습니다.
- Google API를 통해 얻은 데이터는 광고, 판매, 제3자 제공, AI 모델 학습에 절대 사용하지 않으며, [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy)(Limited Use 요구사항 포함)를 준수합니다.

### 3-1. Microsoft OneDrive (`Files.ReadWrite.AppFolder`) 및 NAS/WebDAV
- **OneDrive (선택 사항)**: OAuth 2.0 PKCE(`S256`)로 최소 권한인 **`Files.ReadWrite.AppFolder`**(`offline_access`, `User.Read` 포함)만 요청합니다. OneDrive 내 나루 전용 앱 폴더(`Apps/Naru Mobile Bridge`) 밖의 파일에는 접근하지 않습니다.
- **NAS / WebDAV (선택 사항)**: 사용자가 직접 입력한 **HTTPS** 주소로만 전송하며, 암호화되지 않은 HTTP 통신과 리디렉션 우회를 차단합니다.

### 4. 암호화 및 마스킹
- **기본값 암호화 ON**: 텍스트 로그(`YYYY-MM-DD.jsonl`)와 녹음 파일(`.m4a.naru`)은 사용자 기기에서 생성한 `NARU_KEY`로 **AES-256-GCM** 암호화된 뒤 업로드됩니다.
- **평문 모드 / 웹훅(선택 사항)**: 사용자가 명시적으로 평문 모드를 켜거나 외부 웹훅을 활성화하면 기기 내 마스킹(`Masker`: OTP, 카드번호, 계좌번호, 주민등록번호)이 강제로 적용됩니다.
- 개발자는 사용자의 `NARU_KEY`를 알 수 없으며 보관하지 않습니다.

### 5. 제3자 분석·광고 SDK 없음
나루는 순수 Android Java 및 표준 SDK로만 빌드되며 광고, 분석, 크래시 리포팅 등 어떠한 제3자 추적 SDK도 포함하지 않습니다.

### 6. 데이터 보관·연결 해제·삭제
- **앱 내 연결 해제**: `1단계/2단계`의 **해제** 버튼으로 기기 내 OAuth 토큰을 즉시 삭제할 수 있습니다.
- **Google 계정 권한 철회**: [Google 계정 보안 설정](https://myaccount.google.com/permissions)에서 언제든 Naru의 접근 권한을 철회할 수 있습니다.
- **Microsoft 계정 권한 철회**: [Microsoft 계정 앱 권한 관리](https://account.live.com/consent/Manage)에서 언제든 Naru의 접근 권한을 철회할 수 있습니다.
- **저장된 데이터 삭제**: 본인의 Google Drive에서 `Naru_Archive/` 폴더를 삭제하면 모든 보관 데이터가 즉시 삭제됩니다.
- **기기 내 데이터 삭제**: 앱 저장소 삭제 또는 앱 제거 시 `outbox.db`, `NARU_KEY`, 설정값이 모두 삭제됩니다.

### 7. 문의
개인정보 처리방침 또는 보안 관련 문의는 공개 GitHub 이슈를 통해 접수합니다:
- https://github.com/nowwcastle-sudo/naru/issues

---

## English

### 1. No Developer Server
**Naru** (`io.github.nowwcastle.naru`) operates **no developer-run servers, databases, or telemetry endpoints**. Captured data stays inside app-private Android storage (`MODE_PRIVATE`) until uploaded directly to **your own Google Drive (`Naru_Archive/`), Microsoft OneDrive (App Folder), HTTPS NAS/WebDAV server**, or an optional webhook URL that **you** configure.

### 2. Data Processed
- **App Notifications (`NotificationListenerService`)**: Title, text, sender, channel ID, and timestamp from non-excluded apps after you grant notification access.
- **SMS (`RECEIVE_SMS`, opt-in in `full` variant only)**: Sender, body, and timestamp when explicitly enabled. The Play-compliant `core` variant does **not** declare `RECEIVE_SMS`.
- **Audio Recordings (SAF, default OFF)**: Newly created files strictly inside a folder you explicitly pick via Android's Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE`). Naru does **not** declare `MANAGE_EXTERNAL_STORAGE`.
- **Cloud Account Info**: Stored locally only to display which Drive/OneDrive account is linked. OAuth tokens and WebDAV credentials never leave the device except to the configured provider and are excluded from settings export.

### 3. Google API Scope (`drive.file`) & Limited Use
Naru requests only the single non-sensitive scope **`https://www.googleapis.com/auth/drive.file`** using OAuth 2.0 PKCE (`S256`).
- Naru can access **only** the `Naru_Archive/` folder and files it creates itself.
- Naru cannot list, read, modify, or delete unrelated files in your Google Drive.
- Naru's use and transfer of information received from Google APIs adheres to the [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy), including the Limited Use requirements.

### 3-1. Microsoft OneDrive (`Files.ReadWrite.AppFolder`) & NAS/WebDAV
- **OneDrive (optional)**: Uses OAuth 2.0 PKCE (`S256`) with minimal delegated scopes (`Files.ReadWrite.AppFolder`, `offline_access`, `User.Read`). Naru can access only its dedicated App Folder and cannot read or modify unrelated OneDrive files.
- **NAS / WebDAV (optional)**: Connects strictly over **HTTPS** to a server URL you provide, refusing cleartext HTTP and cross-host redirects.

### 4. Encryption & Masking
- **Encrypted by Default**: Daily JSONL event logs and 64KB-chunked audio blobs (`.m4a.naru`) are encrypted on-device with **AES-256-GCM** using your user-owned `NARU_KEY`.
- **Optional Plaintext / Webhook Mode**: Enabling plaintext mode or an optional outbound webhook enforces on-device sensitive-data redaction (`Masker` for OTPs, card numbers, bank accounts, and Korean RRNs).
- The developer never receives or stores your `NARU_KEY`.

### 5. Zero Third-Party Tracking
Naru is built purely with Android SDK + JDK classes. It embeds **no ads, analytics, crash-reporting, or third-party telemetry SDKs**.

### 6. Revocation & Deletion
- Tap **Disconnect** in Naru to delete locally stored OAuth tokens.
- Revoke Google Drive access anytime at [Google Account Permissions](https://myaccount.google.com/permissions).
- Revoke Microsoft OneDrive access anytime at [Microsoft Account App Permissions](https://account.live.com/consent/Manage).
- Delete `Naru_Archive/` in your Google Drive to erase all synced archives.
- Clear app data or uninstall Naru to erase local queues, preferences, and `NARU_KEY`.

### 7. Contact & Source Code
- Source code (MITNC-1.0 / `LicenseRef-MITNC-1.0`): https://github.com/nowwcastle-sudo/naru
- Privacy / security issues: https://github.com/nowwcastle-sudo/naru/issues
