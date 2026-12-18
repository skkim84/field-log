# 현장 기록 — 안드로이드 설치형 앱 (31판)

웹판(`index.html`)을 WebView 로 감싼 앱이다. 화면과 기능은 웹판과 같고, 저장 위치만 다르다.

## 저장 구조

| 무엇 | 웹(브라우저) | 앱(APK) |
|---|---|---|
| 사진·영상 | IndexedDB(브라우저 저장소, 비워질 수 있음) | **`getFilesDir()/photos/` 의 실제 파일** |
| 메모·폴더·분류 | localStorage | localStorage + **`getFilesDir()/meta.json`** (같은 내용을 파일로도 남김) |
| 백업 ZIP | 폰 다운로드 폴더 | 폰 다운로드 폴더(MediaStore Downloads) |

앱은 켜질 때 `http://127.0.0.1:8731/` 에 작은 HTTP 서버(`FileServer`)를 열고, 그 서버가
`assets/index.html` 을 `fl-native` 표시와 함께 내려준다. 페이지는 같은 출처의 `/api/*` 로 파일을 주고받는다.

- `GET /p?key=K` — 파일(Range 지원, 영상 넘겨 보기용)
- `POST /api/file?key=K&mime=M` — 본문을 파일로 저장
- `DELETE /api/file?key=K`
- `GET /api/keys` — 저장된 키 목록(`scanMissing` 이 빈 기록을 찾을 때 씀)
- `GET|POST /api/meta` — 메타 JSON. **빈 `{}` 로 기존 파일을 덮지 않는다.**
- `GET /api/info` — 사용량·남은 공간
- `POST /api/export?name=N` — 다운로드 폴더로 저장(백업 ZIP, 사진 저장)

키는 `id`, `raw:id`, `th:id`, `vid:id` 이고 파일 이름은 `:` 를 `_` 로 바꾼 뒤 확장자를 붙인다(`files.json` 이 대응표).

카메라 촬영은 `MediaStore.ACTION_IMAGE_CAPTURE`/`ACTION_VIDEO_CAPTURE` 로 열고, 찍힌 원본은
갤러리(`Pictures/현장기록`, `Movies/현장기록`)에도 한 장 남는다. 앱은 그 파일을 한 번 더 내부 저장소로 복사한다.

## 빌드

```bash
# JDK 17, Android SDK 35, Gradle 8.7
export JAVA_HOME=...  ANDROID_HOME=...
mkdir -p android/app/src/main/assets && cp index.html android/app/src/main/assets/index.html
cd android && gradle assembleRelease --no-daemon
# 결과: android/app/build/outputs/apk/release/app-release.apk
```

서명 키는 저장소 밖 `/workspace/keystores/fieldlog.jks`(env `FL_KEYSTORE` 로 바꿀 수 있음, 비밀번호 `android`).
**같은 키로 서명해야 폰에서 앱을 지우지 않고 덮어 설치된다.** 이 파일이 없으면 AGP 기본 debug 키로 서명되어,
기존에 설치된 앱 위에 설치되지 않는다(지우고 다시 설치해야 하며 내부 저장소의 사진도 함께 사라진다).

빌드한 APK 는 `dl/field-log.apk` 로 복사해 두면 GitHub Pages 주소로 내려받을 수 있다.
설치 안내 페이지는 `dl/index.html`.

## CI

GitHub App 권한에 `workflows` 가 없어 `.github/workflows/` 로 푸시할 수 없다.
워크플로 정의는 `ci/android-build.yml` 에 두었다. 권한이 생기면 `.github/workflows/android.yml` 로 복사하면 된다.
CI 에서 빌드하면 키가 없어 debug 키로 서명되므로, 배포용 APK 는 위의 키로 로컬 빌드하는 편이 안전하다.

## 아직 안 되는 것

- 아이폰(iOS) 빌드 없음.
- 앱 데이터를 지우거나 앱을 삭제하면 내부 저장소의 사진도 사라진다(그래서 백업 버튼이 있다).
- 클라우드 자동 동기화 없음.
- Play 스토어 배포 아님(직접 설치).
