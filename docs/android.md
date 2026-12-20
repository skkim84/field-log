# 현장 기록 — 안드로이드 설치형 앱 (33판)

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
- `POST /api/file?key=K&mime=M` — 본문을 파일로 저장. 응답 `{"ok":true,"size":<실제로 쓰인 바이트 수>}`
- `DELETE /api/file?key=K`
- `GET /api/keys` — 저장된 키 목록(`scanMissing` 이 빈 기록을 찾을 때 씀)
- `GET|POST /api/meta` — 메타 JSON. **빈 `{}` 로 기존 파일을 덮지 않는다.**
- `GET /api/info` — 사용량·남은 공간
- `POST /api/export?name=N` — 다운로드 폴더로 저장(백업 ZIP, 사진 저장, PPTX)

키는 `id`, `raw:id`, `th:id`, `vid:id` 이고 파일 이름은 `:` 를 `_` 로 바꾼 뒤 확장자를 붙인다(`files.json` 이 대응표).

## 33판에서 고친 것 (계층 폴더·이동/합치기·PPTX 제목)

- **폴더 계층(`parentId`)**: 폴더가 `{id, name, parentId}` 를 가지며 최상위는 `parentId` 가 없다. 예전 폴더(`parentId` 없음)는 그대로 최상위로 동작한다. 기록은 `e.folder`(이름)와 `e.folderId` 를 함께 저장하고, 예전 기록(`folderId` 없음)은 이름으로 폴더를 찾아 호환된다.
- **탐색 · 브레드크럼**: 폴더 안에 들어가면 상단에 `전체 › 상위 › 하위` 경로와 `+ 하위 폴더` 버튼이 뜨고, 목록 위에 하위 폴더 카드(미리보기·건수)가 보인다. 폴더 탐색기는 전체 트리를 들여쓰기로 보여 준다.
- **폴더 이동/합치기**: 폴더 편집 창에서 다른 폴더 아래로 이동, 최상위로 빼기, 다른 폴더에 합치기(합치고 원래 폴더 삭제 또는 빈 폴더 남기기), 이 폴더 아래 하위 폴더 만들기. 자기 자신이나 자신의 하위 폴더로는 옮기거나 합칠 수 없다(순환 방지).
- **기록 이동/복사**: 선택 이동·복사 창이 계층 경로(`선샤인 출장 기록 > 1번 샘플`)를 보여 주고 하위 폴더를 고를 수 있다.
- **폴더 삭제**: 하위 폴더가 있으면 ① 폴더만 삭제(하위 폴더·직속 기록은 상위 폴더 또는 최상위로 올림) ② 폴더와 하위 폴더·기록 모두 삭제 중에 고른다.
- **PPTX**: 상위 폴더에서 PPT를 만들면 그 폴더에 직접 담긴 기록과 모든 하위 폴더의 기록을 폴더 순서대로 하나의 PPTX로 묶는다. 슬라이드 제목은 폴더 계층 경로(예: `선샤인 출장 기록 1번 샘플  |  현장 점검 기록`)를 쓰고, 폴더가 바뀌는 슬라이드 경계에서는 2열이 섞이지 않도록 빈 칸으로 맞춘다. 기존 16:9 2열·`custGeom` 필기·동영상 H.264 자동 변환 규격은 그대로다.
- **백업 ZIP/메타**: 백업이 현재 폴더의 하위 폴더 기록까지 포함하고 `기록목록.json` 에 `folders`(`id/name/parentId`)와 각 기록의 `folderId`·`folderPath` 를 남긴다. `meta.json` 에도 `fl/folders`(parentId 포함)와 각 기록의 `folderId` 가 그대로 저장된다.

## 32판에서 고친 것 (손글씨·표시 저장)

증상: 사진을 찍고 펜으로 표시를 한 뒤 저장하면 표시가 빠지고 원본 사진만 남았다.

- **저장 경로**: 앱 모드의 합성본(표시가 구워진 사진)을 `canvas.toDataURL`(큰 base64 문자열) 대신 **`canvas.toBlob` → 바이트에 EXIF 삽입(`embedMetaBytes`) → Blob POST** 로 바꿨다. 큰 카메라 사진에서 메모리 사용이 크게 준다.
- **재시도·검증**: `nativePut` 이 실패하면 두 번 더 시도하고, 응답의 `size` 가 보낸 바이트 수와 같는지 확인한다. `FileServer.putFile` 이 실제 파일 크기를 돌려준다.
- **실패 대바**: 전체 크기 업로드가 실패하면 2048px로 줄여 다시 올린다(성공하면 기록에 `scaled=1`). 둘 다 실패하면 성공한 척하지 않고 편집창을 유지한 채 경고를 보여 준다. 획(표시)과 메모는 사진 업로드 전에 기록(localStorage + meta.json)에 먼저 적어 두어 사라지지 않는다.
- **중복 인코딩 방지**: 확대 창을 닫을 때 올린 합성본(`zoomPut`)을 같은 획으로 저장할 때는 다시 인코딩하지 않고 재사용한다.
- **동시성**: 앱에서 기록을 다시 열어 불러오는 중(`photoGet`)에 사용자가 이미 그리기 시작했으면 늦게 온 캔버스를 갈아엎지 않는다.
- **목록 썸네일**: 목록·탐색기는 `th:id`(작은 썸네일)을 쓰고, 뷰어만 원본 `id` 를 읽는다. 전에는 목록에서도 원본을 읽어 메모리를 많이 썼다.
- **뒤로가기**: 앱의 뒤로가기 키가 열려 있는 확대·편집·뷰어·탐색기창을 하나씩 닫는다(`window.__flBack`). 다 닫혔을 때만 앱을 닫는다.
- **보고서 버튼**: 앱에는 `prompt:` 링크를 받을 곳이 없어 `기록 복사`(클립보드로 기록 텍스트 복사)로 바꿔 두었다. `http://127.0.0.1` 밖의 URL 이동은 WebViewClient 가 막는다.
- **썸네일 첫 표시**: 사진을 추가한 직후 `th:` 쓰기가 끝나면 목록을 다시 그린다.
- **복구**: 예전 판에서 합성본 저장만 실패해 기록(`strokes`)에만 남은 표시는 기록을 다시 열면 원본(raw) 위에 되살려 보이고, 그대로 저장하면 사진에 다시 굽는다. 원본(raw)이 없어도 기록의 획을 합성본 위에 올려 보여 준다.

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
