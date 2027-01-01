## 하네스: 안드로이드 일기 앱

**목표:** 서버 없이 폰에만 저장되는 텍스트 일기 앱을 만들고, 업데이트해도 일기를 잃지 않게 유지한다.

**호출 조건:** 일기 앱의 설계·구현·기능 추가·버그 수정을 요청받으면 `diary-app-orchestrator` 스킬을 사용한다. 빌드·APK·폰 설치만 요청받으면 `android-build` 스킬을 사용한다. 현황 질문이나 무관한 편집에는 직접 답한다.

**변경 기록:** 이 프로젝트의 파일을 바꾸면 작업이 끝날 때마다 커밋하고 GitHub에 올린다. 공개 저장소이므로 `diary-app-orchestrator` 스킬의 2단계 규칙(올리기 전 검사 포함)을 따른다.

**제품 기준:** `docs/requirements.md`

**변경 이력:**
| 날짜 | 변경 내용 | 대상 | 사유 |
| --- | --- | --- | --- |
| 2027-01-01 | Harness v2로 처음 구성 | 전체 | - |
| 2027-01-01 | SDK 설치 명령을 Android CLI로 교체, 사용 통계 끄기와 라이선스 범위 명시 | android-build | `sdkmanager` 폐기, 통계 기본 수집 확인 |
| 2027-01-01 | 모노톤·다크모드 규칙과 QA 항목 추가 | diary-app-conventions, diary-app-orchestrator | 사용자 요구 R12, R13 |
| 2027-01-01 | 공개 GitHub 저장소 사용 규칙과 올리기 전 검사 추가 | diary-app-orchestrator | 사용자가 공개 저장소를 선택 |
| 2027-01-01 | 변경이 있을 때마다 올리도록 바꾸고 README 갱신 규칙 추가 | diary-app-orchestrator, CLAUDE.md | 사용자 요청 |
| 2027-01-01 | 바로 입력·휴지통 규칙과 QA 항목 추가, 기능 순서의 기준을 설계 문서로 통일 | diary-app-conventions, diary-app-orchestrator | 사용자가 승인한 R14~R18 |
| 2027-01-01 | 삼성 폰의 "보안 위험 자동 차단" 안내 추가 | android-build | 실제로 쓰는 폰의 설치가 막힐 수 있음 |
| 2027-01-01 | `build.sh`가 테스트를 매번 다시 실행하고 개수를 표시 | android-build | Gradle이 이전 결과를 재사용해 다시 확인한 것처럼 보였음 |
| 2027-01-01 | 파일 검색을 프로젝트 폴더로 제한 | agents 3개 | 홈 폴더까지 검색해 사용자의 Mac에 접근 허용 창이 뜸 |
