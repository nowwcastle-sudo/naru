# 나루 (Naru)

[English](README.md) | 한국어

<p align="center">
  <a href="https://nowwcastle-sudo.github.io/naru/?lang=ko">
    <img src="docs/og-card.png" alt="Naru v2.3.0 : 알림·선택형 문자·녹음을 기기에서 암호화해 본인 클라우드로 보내는 안드로이드 브리지" width="100%">
  </a>
</p>

<p align="center">
  <a href="https://github.com/nowwcastle-sudo/naru/releases/latest"><img src="https://img.shields.io/github/v/release/nowwcastle-sudo/naru?label=release&color=006947" alt="Release v2.3.0"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MITNC--1.0-1d2227.svg" alt="License: MITNC-1.0"></a>
  <a href="https://nowwcastle-sudo.github.io/naru/?lang=ko"><img src="https://img.shields.io/badge/website-live-006947.svg" alt="소개 페이지"></a>
  <img src="https://img.shields.io/badge/third--party%20SDKs-0-006947.svg" alt="외부 SDK 0개">
  <img src="https://img.shields.io/badge/Android-10%2B%20(API%2029--36)-1d2227.svg" alt="Android 10+">
</p>

**나루(Naru)**는 별도 개발자 서버나 외부 SDK 없이 휴대폰 알림·선택형 문자·녹음을 기기 안에서 먼저 가리고 암호화(`AES-256-GCM`)해 내 **Google Drive(`Naru_Archive/`)**, **Microsoft OneDrive(개인 계정 앱 전용 폴더)**, 또는 **개인 HTTPS NAS / WebDAV**에 직접 저장하고, 내 AI 비서가 안전하게 읽고 정리하도록 이어 주는 초경량 안드로이드 브리지(`~337 KB`, 순수 Android Java)입니다.

- **소개 페이지 (일반 사용자용)**: [nowwcastle-sudo.github.io/naru](https://nowwcastle-sudo.github.io/naru/?lang=ko)
- **다운로드**: [GitHub Releases (`v2.3.0`)](https://github.com/nowwcastle-sudo/naru/releases/latest)
- **개인정보 · 디자인 문서**: [PRIVACY.md](PRIVACY.md) · [docs/DESIGN.md](docs/DESIGN.md)

---

## `v2.3.0` 주요 변경 사항

- **앱 단독 클라우드 자동 재암호화 (AI·PC 불필요)**: 새 키로 교체할 때 나루 앱이 직접 기기 내부 대기열·캐시와 연결된 모든 클라우드(Google Drive, OneDrive, HTTPS NAS/WebDAV)의 과거 기록·64 KB 청크 녹음(디스크 평문 0바이트)·규칙을 새 키로 재암호화·검증한 뒤 이전 파일과 이전 키를 자동 삭제합니다. 원격 규칙 수신은 **현재 활성 키만** 신뢰합니다.
- **다중 신호 점수 기반 분류 엔진 (`1,436개` 한영 앱 + OS 런타임 신호 5종 + 브라우저 웹 푸시)**: 단순 순서형 조건문 대신 다중 신호 가산 점수·여유 폭 기반 보류 구조를 도입하고 범용 기본 태그 `15종`(`work`, `media`, `news`, `health` 추가), 플레이스토어 앱 분류 정보, 사람이 읽는 알림 채널명, OS 대화 표시, 알림 버튼 문구, 브라우저 웹 푸시 도메인 분석, 같은 앱 안의 세부 의도 분리를 구현했습니다(확장 코퍼스 `400/400` 정확도, 건당 약 `44 µs`).
- **3단계 초기 설정 마법사**: 첫 실행 시 권한 허용, 저장소 연결, AI 비서 연동을 차례로 안내하며, 사이드로드 환경에서 알림 접근이 막히면 Android 13-16 제한된 설정 안내가 자동으로 펼쳐집니다.
- **동등한 1탭 클라우드 3종**: Google Drive PKCE, 기본 앱 ID가 내장된 Microsoft OneDrive PKCE(고급 설정은 접힘), Synology·Nextcloud·ownCloud 프리셋 및 스마트 URL 붙여넣기를 지원하는 HTTPS NAS / WebDAV를 제공합니다.
- **AI 비서 연동 집중 카드 및 자동 슬림 콘솔**: 암호화 환영 테스트 전송과 실제 `3/3` 준비 상태 표시줄을 제공하며, 설정이 끝나면 완료된 카드가 자동으로 접혀 화면이 간결해집니다.
- **일상 동기화 제어 강화**: `1시간` 자동 재개 일시정지, 상단 알림 빠른 버튼(`지금 동기화` / `미분류 정리`), 클릭 가능한 미분류 계기판 타일, 권한 해제 시에만 알리는 무소음 복구 안내를 지원합니다.
- **다중 선택 빠른 교정 및 조회 개선**: 미분류 묶음 다중 선택, 상위 앱 필터 칩, `5초` 일괄 실행 취소, AI 분류 규칙의 내 폰 덮어쓰기, 개인정보 없는 로컬 캐시 가속, 실시간 SMS 타임스탬프 보호를 추가했습니다.

---

## 실제 앱 화면

| 홈 · 실시간 수집 상태 | 저장소 · 암호화 · 진단 및 백업 | 미분류 15종 빠른 교정 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/home_dark.png" width="240" alt="나루 홈과 실시간 수집 상태 화면"> | <img src="docs/screenshots/setup_dark.png" width="240" alt="나루 저장소 서랍, AES-256-GCM 보안, 진단 및 백업 화면"> | <img src="docs/screenshots/quickfix_dark.png" width="240" alt="나루 미분류 빠른 교정 화면"> |
| 종단간 암호화 배지, 3열 대기 건수 계기판, 일시정지·즉시 동기화·테스트 알림, OneUI 배터리 바로가기 | 선택형 NAS/WebDAV · SAF 녹음 백업 서랍, 기본 `AES-256-GCM` 가림 설정, 비밀값 없는 진단·백업 | 최근 48시간 미분류 그룹, 3단계 적용 범위 바, 15개 기본 태그·커스텀 태그, 보호 앱 `ignore` 차단 |

*개인정보가 없는 초기화 안드로이드 기기에서 촬영한 화면입니다(`v2.1.1` 기준 캡처). 기기 언어 설정에 따라 앱 전체 UI가 한국어/영어로 자동 전환됩니다.*

---

## APK 선택 및 검증 (`v2.3.0`)

| 파일 | 권한 | 예상 크기 | SHA-256 | 추천 대상 |
| :--- | :--- | ---: | :--- | :--- |
| **`naru-core.apk`** | 알림 전용 (`RECEIVE_SMS` · `MANAGE_EXTERNAL_STORAGE` 없음) | `344,940 B` (`~337 KB`) | `fb2c794447b1b21b815f5469d866cc20061451d2ee7cfc7a0d2f294a420b3e14` | Google Play 정책 준수 표준 설치 |
| **`naru-full.apk`** | 알림 + 선택형 `RECEIVE_SMS` (`MANAGE_EXTERNAL_STORAGE` 없음) | `344,938 B` (`~337 KB`) | `fa9915de4c4613a200ebccd0ed0abbcda23b1eb96e05f1edcaaa9231f42167df` | 문자 원문까지 직접 수집하려는 사용자 |

- **지원 환경**: Android 10 이상(`minSdk 29`, `targetSdk 36`).
- **공식 릴리즈 서명 인증서(SHA-256)**: `56798d0f4fc8083d8d5e1c12163776dd033984448d9c2d8a53b0c2fdcf217295`
- 각 파일의 정확한 크기와 해시는 [GitHub Releases](https://github.com/nowwcastle-sudo/naru/releases/latest)에 첨부된 `SHA256SUMS.txt`로 확인할 수 있습니다.

---

## 기술 구조 및 보안 규격

일반 사용자용 안내는 [소개 웹사이트](https://nowwcastle-sudo.github.io/naru/?lang=ko)에 분리했으며, 이 README는 개발자·파워유저를 위한 단일 기술 정본입니다.

| 영역 | 세부 규격 |
| :--- | :--- |
| **런타임 · 로컬 큐** | 순수 Android Java, `MODE_PRIVATE` SQLite WAL 큐(`outbox.db`, `db_version: 3`), 긴급 OTP/SMS 2초 빠른 전송 경로, 실시간 SMS 타임스탬프 보호, 녹음 전용 업로드 경로, `1시간` 자동 재개 일시정지, 알림 빠른 버튼(`지금 동기화` / `미분류 정리`), OS 알림 리스너 자동 재연결·권한 해제 알림 |
| **클라우드 저장소 (3종)** | **Google Drive**(OAuth 2.0 PKCE `S256`, 최소 권한 `drive.file` → `Naru_Archive/`) · **Microsoft OneDrive**(`/consumers` PKCE, 기본 앱 ID 내장, `Files.ReadWrite.AppFolder`, 빈 앱 폴더 자동 초기화) · **HTTPS NAS / WebDAV**(RFC 4918 Basic/Bearer, Synology·Nextcloud·ownCloud 프리셋, 스마트 URL 붙여넣기, 임시 업로드 후 `MOVE` 원자적 교체, HTTP·타 호스트 리디렉션 차단) |
| **기기 내 마스킹 (`Masker.java`)** | `[OTP]`, `[CARD]`(Luhn·형식 검증), `[ACCOUNT]`, `[RRN]` 자동 치환 및 날짜(`2027-01-02`)·금액(`18,500원`) 보존. 평문 모드·선택형 웹훅에서는 강제 ON 유지 |
| **암호화 (`Crypto.java`)** | `naru1_` 32바이트 키(`NARU_KEY`), HMAC 서브키(`K_enc`, `K_mac`), 일별 로그 봉투 `{"v":1,"id","ts_ms","nonce","ct"}`(`AES-256-GCM`, AAD `naru:v1:<id>:<ts_ms>`). 녹음 파일: `NARUENC1` 헤더 + `65,536` B 청크 스트리밍 AEAD(`.m4a.naru`) |
| **빠른 교정 · 다중 처리 (`QuickFixBatchBar.java`, `PhoneOverridesCodec.java`)** | 기본 태그 15종(`otp`, `payment`, `delivery`, `chat`, `call`, `email`, `schedule`, `work`, `social`, `media`, `news`, `health`, `promo`, `system`, `ignore`) + 커스텀 정규식 `^[a-z0-9_-]{1,32}$`, 3단계 범위(`sender`, `channel`, `app`), 다중 선택 일괄 교정, 상위 앱 필터 칩, AI 규칙 내 폰 덮어쓰기, 최대 500건 / 64 KB(`rules/phone_overrides.json.naru`), 5초 일괄 실행 취소 |
| **보호 앱 차단 규칙** | `com.samsung.android.messaging`, `com.google.android.apps.messaging`, `com.android.mms`, `com.android.phone`, `com.android.server.telecom` 5종은 **모든 범위**에서 `ignore` 차단 |
| **SAF 녹음 백업** | `ACTION_OPEN_DOCUMENT_TREE` 기반 선택 기능(기본 **OFF**, `MANAGE_EXTERNAL_STORAGE` 미사용), 2회 크기·시각 안정화(`>= 60s`) 확인 후 단방향 업로드 |
| **비밀값 없는 진단 · 백업** | 진단 JSON 복사 및 설정·규칙 내보내기/가져오기에서 OAuth 토큰, `NARU_KEY`, WebDAV 인증값, 웹훅 URL 자동 제외 |

---

## 사용법 및 `tools/naru_read.py` CLI

### 1. 초기 설정 마법사 (3단계)
1. **권한 허용**: 알림 접근 권한(사이드로드 차단 시 Android 13-16 제한된 설정 안내 자동 펼침)과 배터리 최적화 예외를 허용합니다. `naru-full.apk` 사용자는 문자 수신 권한도 선택적으로 켤 수 있습니다.
2. **클라우드 연결**: **Google Drive**(`drive.file`), 개인 **OneDrive**(기본 앱 ID 내장, `AppFolder`), **HTTPS NAS / WebDAV**(Synology·Nextcloud·ownCloud 프리셋 + 스마트 URL 붙여넣기) 중 한 곳을 연결하면 `AGENTS.md`, `tools/naru_read.py`, 비식별 `_meta.json`(`kit_version: 6`)이 자동 설치됩니다.
3. **키 · AI 연동 · 환영 테스트**: `naru1_…` 키를 AI 비서 비밀금고에 `NARU_KEY`로 등록한 뒤, **AI 비서 연결 안내문 복사** 버튼을 눌러 붙여 넣고(비밀키 미포함) 암호화 환영 테스트를 보내 `3/3` 준비 상태를 완료합니다.

### 2. 로컬 복호화 · 관리 CLI
필요 환경: **Python 3.10 이상**, `cryptography`. 반복 조회 시 개인정보 없는 로컬 메타데이터 캐시로 빠르게 응답합니다(`--no-cache`로 비활성화 가능).

```bash
export NARU_KEY="naru1_..."

# 버전, 키, 클라우드 킷, 실제 5줄 복호화 점검, 규칙 상태 확인
python3 tools/naru_read.py --version
python3 tools/naru_read.py doctor --root ./Naru_Archive --agent

# 타임존 지정(--tz) 복호화 조회 (부분 손상·키 교체 시 안전 건너뛰기)
python3 tools/naru_read.py query --root ./Naru_Archive --since 2027-01-01 --tz Asia/Seoul --tag payment --json

# 손상·복호화 실패 1건이라도 즉시 중단 (엄격 모드)
python3 tools/naru_read.py query --root ./Naru_Archive --since 2027-01-01 --strict

# 미분류 묶음 요약 (한 번에 규칙 생성용)
python3 tools/naru_read.py cluster --root ./Naru_Archive --tag unclassified --agent

# 키 교체 후 오프라인 로컬 아카이브 일괄 재암호화 (--dry-run 미리보기 지원)
python3 tools/naru_read.py rekey --root ./Naru_Archive --replace-files --agent

# 64 KB 청크 암호화 녹음 파일 복호화
python3 tools/naru_read.py decrypt-audio --input ./Naru_Archive/2027-01/recordings/call.m4a.naru --output ./call.m4a
```

### 아카이브 폴더 구조 (`kit_version: 6`)

```text
Naru_Archive/
├── AGENTS.md                        # AI 에이전트 수칙 및 3단계 자기개선 절차
├── _meta.json                       # 비식별 연결·킷 정보 (kit_version: 6)
├── tools/naru_read.py               # 복호화·클러스터링·규칙 관리 CLI
├── rules/
│   ├── ai_rules.json.naru           # 암호화된 AI 분류 규칙집
│   └── phone_overrides.json.naru    # 휴대폰으로 역동기화되는 비정규식 규칙
└── YYYY-MM/
    ├── events/YYYY-MM-DD.jsonl      # 일별 AES-256-GCM 봉투 암호화 로그
    └── recordings/                  # 선택형 64 KB NARUENC1 녹음 백업(.m4a.naru)
```

---

## 직접 빌드 · 테스트 · 문서

- **빌드 준비물**: JDK 17/21, Android Build-Tools `36.x`, Platform `android-36`, Python 3.10+.
- **빌드 명령**: `build.bat all` (`core` / `full` 분리 빌드).
- **테스트**: `python -m unittest discover -s tests -p "test_*.py"` (`RepoHygieneTests` 포함).
- **추가 문서**: [PRIVACY.md](PRIVACY.md) · [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) · [docs/DESIGN.md](docs/DESIGN.md) · [docs/HARDENING_AUDIT.md](docs/HARDENING_AUDIT.md)

## 라이선스

**MIT + NO CLAUDE License (`MITNC-1.0`, `LicenseRef-MITNC-1.0`)**를 따릅니다.

- [`LICENSE`](LICENSE) 제2조의 제외 대상(Anthropic, PBC 및 계열사, 크롤러, 학습 파이프라인, Claude 서비스 등)을 **제외한 모든 개인·기업·개발자**는 자유롭게 사용·복제·수정·병합·배포·재라이선스·판매할 수 있습니다.
- 특정 주체 제외 조항이 포함된 소스 공개(Source-Available) 라이선스이므로 OSI 승인 오픈소스 라이선스는 아닙니다. 정확한 전문은 [`LICENSE`](LICENSE)를 확인하세요.
