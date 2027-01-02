# 나루 (Naru)

[English](README.md) | 한국어

[![Release](https://img.shields.io/github/v/release/nowwcastle-sudo/naru?label=release)](https://github.com/nowwcastle-sudo/naru/releases/latest)
[![License: MITNC-1.0](https://img.shields.io/badge/license-MITNC--1.0-blue.svg)](LICENSE)
[![Website](https://img.shields.io/badge/docs-website-0ea5e9.svg)](https://nowwcastle-sudo.github.io/naru/)

**나루(Naru)**는 별도 서버 없이 휴대폰 알림·문자·녹음을 기기에서 직접 암호화(`AES-256-GCM`)해 내 **Google Drive(`Naru_Archive/`)**, **Microsoft OneDrive(개인 계정 앱 전용 폴더)**, 또는 **개인 HTTPS NAS / WebDAV**에 모아 두고, 내 AI 비서가 안전하게 읽고 정리할 수 있도록 이어 주는 초경량 안드로이드 브리지(`~226 KB`, 순수 Android Java, 외부 SDK 0개)입니다.

- **다운로드**: [GitHub Releases (`v2.1.1`)](https://github.com/nowwcastle-sudo/naru/releases/latest)
- **소개 페이지 · 개인정보 처리방침**: [웹사이트](https://nowwcastle-sudo.github.io/naru/) · [PRIVACY.md](PRIVACY.md)

## 실사용 화면

| 홈 & 상태 | Drive · 암호화 키 · AI 안내문 | 미분류 빠른 교정 |
| :---: | :---: | :---: |
| <img src="docs/screenshots/home_dark.png" width="240" alt="나루 홈 및 상태 화면"> | <img src="docs/screenshots/setup_dark.png" width="240" alt="나루 Google Drive, 암호화 키, AI 안내문 복사 화면"> | <img src="docs/screenshots/quickfix_dark.png" width="240" alt="나루 미분류 빠른 교정 화면"> |

*개인정보가 없는 초기화 상태에서 촬영한 실제 앱 화면입니다.*

## 주요 기능

- **실시간 자동 수집**: 앱 알림(`core`·`full`)과 문자메시지(`full` 전용, 알림 미러와 중복 자동 제거)를 날짜별로 저장하며, 긴급 OTP/SMS 2초 빠른 전송 경로와 녹음 전송 경로를 분리합니다.
- **멀티 클라우드 저장소**:
  - **Google Drive** (내장 PKCE, `drive.file` 최소 권한 — `Naru_Archive/` 전용)
  - **Microsoft OneDrive** (개인 Microsoft 계정 `/consumers` 내장 PKCE, `Files.ReadWrite.AppFolder` — 빈 계정 앱 폴더 자동 초기화 포함, 조직 계정은 자체 앱 ID 입력 가능)
  - **NAS / WebDAV** (HTTPS 전용 RFC 4918 Basic/Bearer 인증 — 시놀로지·Nextcloud·개인 서버, 임시 업로드 후 `MOVE` 원자적 교체)
- **한국어 · 영어 자동 UI**: 기기 언어 설정에 따라 앱 전체 화면(설정·분류 교정·알림·안내문)이 한국어 또는 영어로 자동 전환됩니다.
- **통화·음성 녹음 백업 (선택 · SAF)**: 원하는 폴더를 연결해 두면 2회 연속 크기·시각 안정화가 끝난 신규 녹음 파일을 단방향 업로드합니다(기본 **OFF**, `MANAGE_EXTERNAL_STORAGE` 미사용).
- **기기 내 기본 암호화**: 업로드 전 `naru1_` 키로 일별 로그(`YYYY-MM/events/YYYY-MM-DD.jsonl`)와 64 KB 분할 녹음(`.m4a.naru`)을 `AES-256-GCM`으로 잠급니다.
- **개인정보 제어**: 민감정보 마스킹(인증번호·카드·계좌·주민번호) ON/OFF, 수집 제외 앱 선택, 선택형 웹훅 연동(Discord·Slack·표준 JSON) 및 11개 기본 태그 필터를 지원합니다.
- **1탭 빠른 분류 교정 (기본 태그 11종)**: 두 번째 탭에서 미분류 알림을 `otp / payment / delivery / chat / call / email / schedule / social / promo / system / ignore` 또는 커스텀 태그로 한 번에 지정합니다. 범위는 **이 발신자만 / 이 앱·채널 전체 / 이 앱 전체** 3단계이며, 5초 실행 취소와 문자·전화 앱 `ignore` 보호 장치가 있습니다.
- **무설명 AI 연동 & 자기개선**: 클라우드 연결 시 `AGENTS.md`, `tools/naru_read.py`, 비식별 `_meta.json`(`kit_version: 4`)이 자동 설치됩니다. 3단계의 **`AI 비서 연결 안내문 복사`** 버튼을 AI에 한 번만 붙여 넣으면 설명서를 읽고 주기적으로 미분류를 정리합니다.
- **OS 자가복구 · 진단 · 백업**: 알림 리스너 자동 재연결 요청, 권한 해제 경고 배너, 주기 제한 동기화 알림, 1탭 테스트 알림, OneUI 배터리 설정 바로가기, 비밀값을 뺀 진단 JSON 복사 및 설정·규칙 내보내기/가져오기를 제공합니다.

## 어떤 APK를 받으면 되나요?

| 파일 | 권한 | 크기 | 추천 대상 |
|---|---|---|---|
| **`naru-core.apk`** | 알림 전용 (`RECEIVE_SMS`·`MANAGE_EXTERNAL_STORAGE` 없음) | `226,154` B | Google Play 정책 준수 표준 설치 |
| **`naru-full.apk`** | 알림 + 문자(SMS) 수신 (`MANAGE_EXTERNAL_STORAGE` 없음) | `226,156` B | 문자 원문까지 직접 수집하려는 사용자 |

- **지원 환경**: Android 10 이상(`minSdk 29`, `targetSdk 36`).
- **공식 릴리즈 서명 인증서(SHA-256)**: `56798d0f4fc8083d8d5e1c12163776dd033984448d9c2d8a53b0c2fdcf217295`
- 각 파일의 SHA-256 해시는 [GitHub Releases](https://github.com/nowwcastle-sudo/naru/releases/latest)에 함께 첨부된 `SHA256SUMS.txt`로 확인할 수 있습니다.

## 사용 방법

### 1. 앱 초기 설정 (3단계)
1. **권한 설정**: 알림 접근 권한과 배터리 최적화 예외를 허용합니다. `naru-full.apk`를 쓰면 문자 수신 권한도 켤 수 있습니다.
2. **클라우드 연결**: **Google Drive 연결**(`drive.file` 최소 권한)을 누르거나, 아래 **OneDrive**(개인 Microsoft 계정) / **NAS · WebDAV**(HTTPS)를 펼쳐 연결합니다. 연결과 동시에 `AGENTS.md`, `tools/naru_read.py`, `_meta.json`이 자동 설치됩니다.
3. **키 & AI 안내문 복사**: `naru1_...` 키를 AI 비서의 비밀금고에 `NARU_KEY`로 등록한 뒤, 바로 아래 **`AI 비서 연결 안내문 복사`** 버튼을 눌러 AI에게 한 번만 붙여 넣습니다. *(안내문에는 비밀키가 포함되지 않습니다.)*

### 2. AI·PC에서 직접 읽기 (`tools/naru_read.py`)
필요 환경: Python 3.10 이상, `cryptography`.

```bash
export NARU_KEY="naru1_..."

# 버전, 키, 클라우드 킷, 실제 5줄 복호화 점검, 규칙 상태 확인
python3 tools/naru_read.py --version
python3 tools/naru_read.py doctor --root ./Naru_Archive --agent

# 타임존 지정(--tz) 복호화 조회 (부분 손상·키 교체 시 라인 건너뛰기 및 누락 리포트)
python3 tools/naru_read.py query --root ./Naru_Archive --since 2027-01-01 --tz Asia/Seoul --tag payment --json

# 손상·복호화 실패 1건이라도 즉시 중단 (엄격 모드)
python3 tools/naru_read.py query --root ./Naru_Archive --since 2027-01-01 --strict

# 미분류 묶음 요약 (한 번에 규칙 생성용)
python3 tools/naru_read.py cluster --root ./Naru_Archive --tag unclassified --agent

# 암호화된 녹음 파일 복호화
python3 tools/naru_read.py decrypt-audio --input ./Naru_Archive/2027-01/recordings/call.m4a.naru --output ./call.m4a
```

### 아카이브 폴더 구조

```text
Naru_Archive/
├── AGENTS.md                        # AI 에이전트 수칙 및 3단계 자기개선 절차
├── _meta.json                       # 비식별 연결·킷 정보 (kit_version: 4)
├── tools/naru_read.py               # 복호화·클러스터링·규칙 관리 CLI
├── rules/
│   ├── ai_rules.json.naru           # 암호화된 AI 분류 규칙집
│   └── phone_overrides.json.naru    # 휴대폰으로 역동기화되는 비정규식 규칙
└── YYYY-MM/
    ├── events/YYYY-MM-DD.jsonl      # 일별 암호화 이벤트 로그
    └── recordings/                  # 선택형 암호화 녹음 백업(.m4a.naru)
```

## 직접 빌드 및 추가 문서

- **빌드 준비물**: JDK 17/21, Android Build-Tools `36.x`, Platform `android-36`, Python 3.10+.
- **빌드 명령**: `build.bat all` (세부 구조는 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) 참고).
- **문서**: [PRIVACY.md](PRIVACY.md) · [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) · [docs/HARDENING_AUDIT.md](docs/HARDENING_AUDIT.md)

## 라이선스

**MIT + NO CLAUDE License (`MITNC-1.0`, `LicenseRef-MITNC-1.0`)**를 따릅니다.

- [`LICENSE`](LICENSE) 제2조의 제외 대상(Anthropic, PBC 및 계열사, 크롤러, 학습 파이프라인, Claude 서비스 등)을 **제외한 모든 개인·기업·개발자**는 자유롭게 사용·복제·수정·병합·배포·재라이선스·판매할 수 있습니다.
- 특정 주체 제외 조항이 포함된 소스 공개(Source-Available) 라이선스이므로 OSI 승인 오픈소스 라이선스는 아닙니다. 정확한 전문은 [`LICENSE`](LICENSE)를 확인하세요.
