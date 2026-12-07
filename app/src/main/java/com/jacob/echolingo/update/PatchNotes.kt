package com.jacob.echolingo.update

data class PatchNoteEntry(
    val version: String,
    val title: String,
    val items: List<String>,
)

object PatchNotes {
    val HISTORY: List<PatchNoteEntry> = listOf(
        PatchNoteEntry(
            version = "0.6.2",
            title = "Qwen3-ASR · AI 노이즈 제거(GTCRN) · 모델 저장공간 관리",
            items = listOf(
                "최신 차세대 LLM 기반 STT 모델 'Qwen3-ASR 0.6B (int8, ~940MB)' 추가",
                "AI 신경망 노이즈·울림 제거기 'GTCRN (0.5MB)' 토글 추가 (기본 OFF · 켜면 자동 다운로드, 마이크 볼륨 저하 없이 소음/울림만 제거)",
                "💾 설치된 모델 · 저장공간 관리 카드 추가: STT·LLM 모델별 실제 용량(MB/GB) 표시, 개별 원탭 삭제, '사용 안 하는 모델 일괄 정리' 버튼 지원",
            ),
        ),
        PatchNoteEntry(
            version = "0.6.1",
            title = "Whisper 수음 보정 · 3단계 난이도 · 상단 알림 강화",
            items = listOf(
                "음성 전처리 강화: 85Hz 저주파(에어컨·울림) 제거 + 피크 스파이크에 무관한 RMS 기반 자동 레벨링 + 소프트 리미터 적용 (수음 정확도 향상)",
                "옵션 '강한 수음 부스트(최대 8.5배)' 토글 추가 (기본 OFF)",
                "복습 탭 3단계 난이도(🌱 입문 · 🌿 중급 · 🔥 고급) 추가 — 이미 만든 문장만으로 블록 수·함정 단어·힌트·제한시간 자동 조절",
                "수집 중 상단바 알림 고도화: 최근 수집 문장 실시간 표시 + [⏸ 일시중지/재개 · 🧩 지금 정제 · ■ 중지] 원탭 버튼 추가",
                "새 패턴 도착 알림 & 하루 1회 상단바 1분 영어 퀴즈 미리보기 알림 + '상단 퀴즈 알림 테스트' 버튼 추가",
                "v0.6.0 사용자는 이번 업데이트부터 ~1MB 미만 초경량 차분 패치(.elpatch)로 바로 업데이트!",
            ),
        ),
        PatchNoteEntry(
            version = "0.6.0",
            title = "재미있는 4종 연습 모드 · 30분 자동 정제 · 초경량 패치",
            items = listOf(
                "복습 탭 전면 업그레이드: 🔥 연속 학습일(스트릭) · 레벨/XP · 실시간 콤보 시스템 추가",
                "🧩 블록 조립 모드: 소리 내기 어려운 지하철·사무실에서도 단어 칩을 탭해 영어 문장 조립 + 발음 재생",
                "⚡ 60초 스피드 챌린지: 60초 타임어택 4지선다 + 콤보 배수 + 최고 기록 갱신",
                "🎧 자동 쉐도잉 모드: 걸으면서·운전하면서 핸즈프리로 한국어 → 2.5초 생각 → 영어 2회 자동 반복",
                "백그라운드 패턴 자동 정제 주기를 1시간 → 30분으로 단축 (최소 대기 문장 3개, 여유 RAM 확인 후 수집 중에도 실행)",
                "APK 압축 패키징 적용(87MB → ~30MB대) + 이후 업데이트부터 1MB 안팎 초경량 차분 패치(.elpatch) 지원",
            ),
        ),
        PatchNoteEntry(
            version = "0.5.2",
            title = "마이크 음량 복구 · 실시간 음량 표시",
            items = listOf(
                "일부 안드로이드 기기에서 VOICE_RECOGNITION + NoiseSuppressor가 마이크 음량을 과도하게 줄이던 문제 해결 (기본 MIC 프리앰프 복원)",
                "먼 목소리 차단 기본값 완화 (0.010) 및 슬라이더 범위 확장 (0.003~0.050)",
                "마이크 음량 게이지 아래에 '실시간 음량 vs 차단 기준' 숫자 표시 추가",
            ),
        ),
        PatchNoteEntry(
            version = "0.5.1",
            title = "한국어 인식 품질 대폭 개선 · Whisper Turbo 추가",
            items = listOf(
                "Whisper Large-v3-Turbo (최고 정확도) 및 Whisper Small 온디바이스 STT 모델 추가",
                "SenseVoice 한국어 고정(language=\"ko\") 적용으로 중국어/일본어 오인식 대폭 개선",
                "마이크 경로를 VOICE_RECOGNITION + 하드웨어 노이즈 억제(NoiseSuppressor)로 개선",
                "380ms 프리롤 버퍼 + 앞뒤 무음 패딩으로 문장 첫·끝 음절 잘림 해결",
                "수집 중에도 '목소리 다시 등록' 버튼 항상 활성화 (10초간 마이크 자동 일시중지 후 재개)",
                "앱 업데이트 설치 완료 후 기존 캐시 APK 자동 정리",
            ),
        ),
        PatchNoteEntry(
            version = "0.5.0",
            title = "새 앱 아이콘 · 먼 목소리/저품질 차단 · 문장 완결 분리",
            items = listOf(
                "새 EchoLingo 앱 아이콘 적용 (모던 사운드웨이브 말풍선, 적응형/다크테마/알림 아이콘 지원)",
                "먼 목소리 차단 게이트: 증폭 전 원본 음량(RMS)·피크·SNR을 측정해 멀리서 들리는 소리·울림 자동 제외",
                "인식 품질 점수 필터(0.0~1.0): 단음절 파편·반복 오인식·발화 대비 글자 부족 등 저신뢰 인식 자동 차단",
                "문장 완결 기준 자동 분리: 마침표 및 한국어 종결어미 기준으로 완결된 문장마다 깔끔하게 분리 저장",
                "숨 고르기 이어붙이기: 문장 중간에 잠깐 멈춘 미완성 발화는 다음 발화와 자연스럽게 이어붙여 완결",
                "수집 탭 하단에 '먼 목소리 차단' 및 '최소 인식 점수' 조절 슬라이더 추가",
            ),
        ),
        PatchNoteEntry(
            version = "0.4.1",
            title = "앱 내 패치노트 지원",
            items = listOf(
                "수집 탭 상단에 '패치노트' 버튼 추가 및 업데이트 후 첫 실행 시 변경사항 자동 안내",
                "업데이트 알림 카드에서 릴리즈 패치노트 전체 표시 (240자 잘림 해제)",
            ),
        ),
        PatchNoteEntry(
            version = "0.4.0",
            title = "오늘의 10패턴 캐싱 · 순수 로컬 AI · 화면 꺼짐 수집",
            items = listOf(
                "오늘의 10패턴 하루 캐싱(0ms 즉시 로드) + 1회독/2회독 반복 연습 + 즉시 말하기 체크",
                "자유 말하기 질문 사전 캐싱으로 0ms 즉시 시작",
                "반복해서 하는 말 자동 클러스터링 & 집중 강화(🔥 ×N) + 유사 패턴 중복 회피",
                "0.7초 미만·짧은 추임새 수집 차단 + 원탭 '잡음 정리' 버튼",
                "패턴화 중 수집 문장 삭제 잠금(🔒) + 실시간 진행률/로딩 UI",
                "구글 클라우드 API 제거 → 100% 온디바이스 로컬 AI 전용",
                "화면 꺼짐·앱 닫기 후에도 마이크 수집 유지 (WakeLock + START_STICKY + 배터리 제한 해제)",
                "KV 캐시 1536 축소, 출력 토큰 최적화, 메인 스레드 디스크 I/O 제거, STT 가변 멀티스레드",
            ),
        ),
        PatchNoteEntry(
            version = "0.3.0",
            title = "로컬 LLM 안정성 · 품질 안전장치",
            items = listOf(
                "로컬 모드 자동 패턴화 버그 해결 + 발화 단위 커밋 + 3회 실패 시 자동 보류",
                "GPU 폴백 무한 재로딩 수정, SIGSEGV 크래시 방어, 90초 유휴 자동 RAM 해제",
                "단일 발화 1-shot 추출 + 결정론적 코드 검증기(길이·슬롯·근거·예문 매칭)",
                "작은 마이크 음성 자동 증폭 + 무음 에너지 게이트 + SenseVoice 잡음 태그 필터",
                "로컬 LLM 폰 소리 포함 / 충전 중 자동 패턴화 토글 추가",
            ),
        ),
        PatchNoteEntry(
            version = "0.2.6",
            title = "Gemma 4 E2B 10문장 실측 튜닝",
            items = listOf(
                "번역 우선 스키마로 100% strict JSON 달성 및 패턴 다양성 개선",
                "소형 모델 중복 역복사 방지 및 temperature 최적화",
            ),
        ),
        PatchNoteEntry(
            version = "0.2.5",
            title = "GitHub Releases 원클릭 업데이트",
            items = listOf(
                "독립 마이크/폰 소리 ON/OFF 스위치 및 실시간 음량 미터",
                "온디바이스 STT(SenseVoice / Zipformer) 및 LiteRT-LM(Gemma 4 / Qwen3) 다운로드 지원",
                "앱 내 업데이트 확인 및 원클릭 APK 설치 기능 추가",
            ),
        ),
    )
}
