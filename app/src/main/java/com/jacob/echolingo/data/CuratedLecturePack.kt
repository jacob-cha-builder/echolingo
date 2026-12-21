package com.jacob.echolingo.data

/**
 * Built-in curated "Korean-Trap Long-Sentence Lecture Pack" (16 cards).
 * Each card models 20-35 word, 2-sentence connected American storytelling built around the exact
 * grammar/idiom/word-order traps Koreans struggle with most in real spoken English.
 */
object CuratedLecturePack {

    data class LectureCardSpec(
        val trapCategory: String,
        val template: String,
        val meaningKo: String,
        val originKo: String,
        val originEn: String,
        val commonMistakeEn: String,
        val lectureNoteKo: String,
        val examples: List<Example>,
    )

    val CARDS: List<LectureCardSpec> = listOf(
        LectureCardSpec(
            trapCategory = "전치사·동사",
            template = "I was supposed to ___.",
            meaningKo = "원래 ~하기로 되어 있었는데 계획이 틀어졌을 때 쓰는 핵심 표현입니다.",
            originKo = "원래 오늘까지 이 보고서를 끝내기로 되어 있었는데, 갑자기 급한 일이 터졌어. 그래서 내일 오전까지 보내도 될지 물어봐야 할 것 같아.",
            originEn = "I was supposed to finish this report by today, but something urgent came up. I think I'll have to ask if I can send it over by tomorrow morning.",
            commonMistakeEn = "I promised to finish this report until today, so I have to ask if I can send tomorrow.",
            lectureNoteKo = "한국인이 가장 많이 틀리는 두 가지가 합쳐진 문장입니다. ① 마감 기한 '~까지'는 계속 이어지는 until이 아니라 기한을 뜻하는 by를 써야 합니다. ② 예정이 어긋났을 때는 planned보다 was supposed to를 쓰면 원어민 뉘앙스가 확 살아납니다.",
            examples = listOf(
                Example(
                    en = "I was supposed to meet my friend for dinner tonight, but she got stuck at work. We decided to reschedule for Friday so we don't have to rush.",
                    ko = "원래 오늘 저녁에 친구랑 밥 먹기로 되어 있었는데, 친구가 회사에 묶여 버렸어. 서두르지 않게 그냥 금요일로 미루기로 했어.",
                ),
                Example(
                    en = "I was supposed to wake up early and hit the gym before work, but I slept right through my alarm. I'll just have to squeeze in a workout tonight instead.",
                    ko = "원래 일찍 일어나서 출근 전에 헬스장 가기로 했는데 알람을 못 듣고 푹 자버렸어. 대신 오늘 밤에 짬을 내서 운동해야겠어.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "직역 함정",
            template = "My plans fell through because ___.",
            meaningKo = "약속이나 일정이 무산·취소됐을 때 쓰는 자연스러운 미국식 표현입니다.",
            originKo = "이번 주말 친구랑 약속이 갑자기 취소됐어. 친구가 감기에 심하게 걸렸거든, 그래서 그냥 집에서 밀린 넷플릭스나 보며 쉬려고.",
            originEn = "My plans fell through because my friend came down with a bad cold. I guess I'll just stay home this weekend and catch up on some Netflix instead.",
            commonMistakeEn = "My promise with my friend was canceled because he caught a cold, so I will rest at home.",
            lectureNoteKo = "한국어 '약속'을 promise로 직역하면 미국인은 '맹세·서약'으로 오해합니다. 친구·식사 약속은 반드시 plans를 쓰고, 일정이 엎어졌을 때는 fell through를 쓰면 훨씬 자연스럽습니다.",
            examples = listOf(
                Example(
                    en = "My plans fell through because the weather got way too rough for hiking. Instead of wasting the day off, we went to a cozy cafe and talked for hours.",
                    ko = "등산하기엔 날씨가 너무 험해져서 주말 계획이 엎어졌어. 쉬는 날을 그냥 날리는 대신 아늑한 카페에 가서 몇 시간이나 수다를 떨었어.",
                ),
                Example(
                    en = "My plans fell through because everyone ended up being busy at the last minute. Honestly, I'm kind of relieved since I really needed some quiet time to recharge.",
                    ko = "막판에 다들 바빠지는 바람에 약속이 무산됐어. 솔직히 나도 조용히 충전할 시간이 꼭 필요해서 오히려 좀 다행이다 싶어.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "시제·조동사",
            template = "I've been meaning to ___.",
            meaningKo = "계속 ~하려고 마음먹고 있었는데 아직 못 했을 때 쓰는 필수 표현입니다.",
            originKo = "지난주부터 계속 연락하려고 마음먹고 있었는데, 정신없이 바빠서 타이밍을 놓쳤어. 이번 주에 잠깐 커피 한잔할 시간 있어?",
            originEn = "I've been meaning to reach out to you since last week, but work has been crazy. Do you have time to grab a quick coffee sometime this week?",
            commonMistakeEn = "I wanted to contact you from last week, but I was very busy so I missed the timing.",
            lectureNoteKo = "'계속 ~하려고 생각만 하고 못 했다'를 wanted to로 말하면 '과거에 원했다'는 뜻만 남습니다. 현재완료 진행형 I've been meaning to를 쓰면 '지금까지도 마음에 두고 있었다'는 미안함과 진심이 한 번에 전달됩니다.",
            examples = listOf(
                Example(
                    en = "I've been meaning to clean out my closet for months, but I keep putting it off. I'm finally going to tackle it this Sunday and donate what I don't wear.",
                    ko = "몇 달째 옷장 정리하려고 마음먹고 있었는데 자꾸 미루게 되네. 이번 일요일엔 드디어 해치우고 안 입는 옷들은 기부하려고.",
                ),
                Example(
                    en = "I've been meaning to try that new ramen spot downtown, and everyone says it's amazing. Let's head over there right after work before the line gets too long.",
                    ko = "시내에 새로 생긴 라멘집 계속 가보려고 했는데 다들 진짜 맛있대. 줄 길어지기 전에 퇴근하자마자 바로 가보자.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "긴 문장 연결",
            template = "I ended up ___.",
            meaningKo = "원래 의도와 달리 결국 ~하게 되어버렸다는 스토리텔링 연결 패턴입니다.",
            originKo = "잠깐만 확인하고 일찍 자려고 했는데, 결국 새벽 두 시까지 야근하고 말았어. 그래서 오늘은 하루 종일 커피 없이는 못 버틸 것 같아.",
            originEn = "I only meant to check one thing before bed, but I ended up working until two in the morning. There's no way I'm getting through today without extra coffee.",
            commonMistakeEn = "I tried to sleep early, so finally I worked until 2 AM. Today I can't endure without coffee.",
            lectureNoteKo = "한국인은 '결국'을 무조건 finally로 번역하지만, finally는 '오래 기다린 좋은 결과'에 어울립니다. 의도치 않게 흘러간 결과에는 반드시 ended up + 동명사(-ing)를 써야 자연스러운 영어 스토리텔링이 됩니다.",
            examples = listOf(
                Example(
                    en = "I went to the mall just to look around, and I ended up buying way more than I planned. At least everything I picked up was on sale, so I don't feel too bad.",
                    ko = "그냥 구경만 하려고 쇼핑몰에 갔다가 결국 계획보다 훨씬 많이 사버렸어. 그래도 고른 게 다 세일 중이라서 그렇게 죄책감은 안 드네.",
                ),
                Example(
                    en = "I missed the last express train, so I ended up taking a cab all the way home. It cost a fortune, but at least I didn't have to wait in the freezing rain.",
                    ko = "막차 급행을 놓쳐서 결국 집까지 내내 택시를 타고 왔어. 돈은 엄청 나왔지만 그래도 찬 비 맞으며 안 기다려도 돼서 다행이었어.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "어순 전환",
            template = "It's not that ___, it's just that",
            meaningKo = "'A라서가 아니라 그냥 B라서 그래'라고 오해를 부드럽게 풀며 길게 설명하는 어순 패턴입니다.",
            originKo = "그 제안이 마음에 안 들어서 거절하는 게 아니라, 그냥 지금 일정이 너무 빡빡해서 그래. 다음 달에 여유가 생기면 꼭 같이 해보고 싶어.",
            originEn = "It's not that I don't like your idea, it's just that my schedule is completely packed right now. I'd love to jump on it once things calm down next month.",
            commonMistakeEn = "Not because I dislike your idea, just my schedule is very tight now. Next month I want to do together.",
            lectureNoteKo = "한국어는 '~해서가 아니라'를 문장 앞뒤에 길게 늘어놓지만, 영어는 It's not that [오해할 이유], it's just that [진짜 이유] 틀에 꽂아 넣으면 2문장 이상 긴 해명도 막힘없이 깔끔하게 떨어집니다.",
            examples = listOf(
                Example(
                    en = "It's not that I don't want to hang out tonight, it's just that I'm totally wiped out from work. Can we take a rain check and grab drinks on Saturday instead?",
                    ko = "오늘 밤에 놀기 싫어서가 아니라, 그냥 일 때문에 완전히 녹초가 돼서 그래. 다음으로 미루고 대신 토요일에 한잔할래?",
                ),
                Example(
                    en = "It's not that the phone is broken, it's just that the battery drains way too fast lately. I'm thinking about holding off until the new model comes out this fall.",
                    ko = "폰이 고장 난 건 아닌데, 그냥 요즘 배터리가 너무 빨리 닳아서 그래. 올가을에 새 모델 나올 때까지 좀 버텨볼까 생각 중이야.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "시제·조동사",
            template = "I should've ___.",
            meaningKo = "지나간 일에 대해 '그때 ~했어야 했는데'라고 강하게 후회할 때 쓰는 표현입니다.",
            originKo = "진작 비행기 표를 미리 예매해 둘걸 그랬어, 가격이 거의 두 배로 뛰었네. 지금이라도 바로 예약하지 않으면 자리가 아예 없을 것 같아.",
            originEn = "I should've booked my flight earlier because the prices have nearly doubled since last week. If I don't lock in a seat right now, everything is going to sell out.",
            commonMistakeEn = "I had to book the airplane ticket early, the price became two times. Now maybe no seats.",
            lectureNoteKo = "한국인이 가장 많이 헷갈리는 조동사 함정입니다. had to는 '실제로 해야 해서 했다'는 뜻이고, '했어야 했는데 안 했다(후회)'는 반드시 should've + p.p.를 써야 의미가 정확히 통합니다.",
            examples = listOf(
                Example(
                    en = "I should've listened to you and brought a heavier jacket before we left the house. The wind picked up out of nowhere, and now I'm freezing out here.",
                    ko = "집 나서기 전에 네 말 듣고 두꺼운 겉옷 챙겨 올걸 그랬어. 갑자기 바람이 거세져서 지금 밖에서 얼어 죽겠네.",
                ),
                Example(
                    en = "I should've backed up all my photos before updating my phone last night. Now I'm panicking because half of my trip pictures aren't showing up in the gallery.",
                    ko = "어젯밤에 폰 업데이트하기 전에 사진부터 다 백업해 둘걸 그랬어. 지금 여행 사진 반이 갤러리에 안 떠서 멘붕이야.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "직역 함정",
            template = "It turns out ___.",
            meaningKo = "'알고 보니 ~더라 / 결국 ~인 걸로 밝혀졌다'를 말하는 원어민 스토리텔링 핵심 표현입니다.",
            originKo = "처음엔 내 노트북이 완전히 고장 난 줄 알았는데, 알고 보니 충전기 선만 빠진 거였어. 서비스센터까지 갈 뻔했는데 정말 다행이지 뭐야.",
            originEn = "At first I thought my laptop was completely dead, but it turns out the charger was just loose. I almost dragged it all the way to the repair shop for nothing.",
            commonMistakeEn = "First I thought my laptop broke, but later I knew only the charger line was out.",
            lectureNoteKo = "'알고 보니'를 I knew later로 직역하면 영어로는 매우 어색합니다. 반전이나 새롭게 알게 된 사실을 말할 때는 무조건 It turns out (that) + 주어 + 동사 구조를 꺼내면 이야기가 확 살아납니다.",
            examples = listOf(
                Example(
                    en = "I was nervous about the new manager, but it turns out she's super easygoing and supportive. Our whole team already feels a lot more comfortable speaking up in meetings.",
                    ko = "새 팀장님 때문에 긴장했는데, 알고 보니 엄청 털털하고 잘 챙겨주는 분이시더라. 덕분에 우리 팀 전체가 회의에서 훨씬 편하게 의견을 내고 있어.",
                ),
                Example(
                    en = "We waited in line for forty minutes, and it turns out the restaurant had already run out of their signature dish. We ended up grabbing tacos across the street instead.",
                    ko = "40분이나 줄 서서 기다렸는데, 알고 보니 그 식당 대표 메뉴가 이미 다 떨어졌더라. 그래서 결국 길 건너편에서 타코를 먹었어.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "직역 함정",
            template = "It's been bugging me that ___.",
            meaningKo = "'계속 신경 쓰인다 / 마음에 걸린다'를 자연스럽게 표현하는 미국 구어체 패턴입니다.",
            originKo = "어제 회의에서 내가 말을 너무 세게 한 것 같아서 계속 신경 쓰여. 오해가 쌓이기 전에 오늘 점심시간에 따로 불러서 얘기해 봐야겠어.",
            originEn = "It's been bugging me that I sounded too harsh during yesterday's meeting. I should pull him aside at lunch today and clear the air before it gets awkward.",
            commonMistakeEn = "I care about that I spoke too strong in yesterday meeting. I will call him at lunch.",
            lectureNoteKo = "한국어 '신경 쓰인다'를 I care about으로 쓰면 '나는 그걸 소중히 여긴다'는 정반대 뉘앙스가 됩니다. 거슬리고 마음에 걸릴 때는 It's been bugging me (또는 on my mind)를 쓰세요!",
            examples = listOf(
                Example(
                    en = "It's been bugging me that there's a weird rattling noise coming from my car whenever I brake. I'm going to drop it off at the mechanic first thing tomorrow morning.",
                    ko = "브레이크 밟을 때마다 차에서 이상한 달그락 소리가 나서 계속 신경 쓰여. 내일 아침 첫 일정으로 정비소에 맡겨야겠어.",
                ),
                Example(
                    en = "It's been bugging me that I still haven't replied to her email from two weeks ago. I'll sit down right after dinner and write her a thoughtful response.",
                    ko = "2주 전에 온 그녀의 이메일에 아직도 답장을 못 한 게 계속 마음에 걸려. 저녁 먹자마자 앉아서 정성껏 답장 써야겠어.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "어순 전환",
            template = "The reason I ___ is that",
            meaningKo = "한국어 '왜냐면 ~해서 그래'를 영어식 결론 우선 어순으로 길게 정리하는 핵심 뼈대입니다.",
            originKo = "내가 굳이 이 주제를 다시 꺼낸 이유는, 지금 방향을 안 잡으면 나중에 두 배로 고생할 것 같아서야. 오늘 10분만 투자해서 확실히 정하고 가자.",
            originEn = "The reason I brought this up again is that we'll waste twice as much time later if we don't align now. Let's take ten minutes today to lock down the plan.",
            commonMistakeEn = "I talked this topic again because if we don't decide now, later we will suffer double.",
            lectureNoteKo = "한국어는 '왜냐면 ~하기 때문이야'로 이유를 뒤에 붙이다 문장이 길어지면 꼬입니다. 영어는 The reason I [행동] is that [이유]로 시작하면 아무리 긴 논리도 프로페셔널하게 한 번에 정리됩니다. (주의: is because 대신 is that이 정석!)",
            examples = listOf(
                Example(
                    en = "The reason I switched to this new app is that it saves me at least thirty minutes every morning. Once you get used to the layout, it's way smoother than the old one.",
                    ko = "내가 이 새 앱으로 갈아탄 이유는 매일 아침 최소 30분은 아껴주기 때문이야. 화면 구성에 한 번 익숙해지면 예전 것보다 훨씬 매끄러워.",
                ),
                Example(
                    en = "The reason I didn't say anything yesterday is that I wanted to double-check the numbers first. Now that everything matches up, I'm ready to share the final update with the team.",
                    ko = "어제 내가 아무 말도 안 한 이유는 숫자를 먼저 한 번 더 확인하고 싶었기 때문이야. 이제 다 맞으니까 팀에 최종 결과를 공유할 준비가 됐어.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "전치사·동사",
            template = "I'm having a hard time ___.",
            meaningKo = "'요즘 ~하는 데 애를 먹고 있다 / 좀처럼 잘 안 된다'는 진행감 있는 표현입니다.",
            originKo = "요즘 밤에 쉽게 잠들지 못해서 애를 먹고 있어. 자기 전에 휴대폰 보는 습관을 끊어야 하는데, 막상 누우면 자꾸 손이 가네.",
            originEn = "I'm having a hard time falling asleep at night lately. I know I need to stop scrolling on my phone in bed, but I keep reaching for it anyway.",
            commonMistakeEn = "It is difficult to sleep well at night these days. I have to quit phone habit before sleep.",
            lectureNoteKo = "단순히 It is difficult to~라고 하면 교과서 설명처럼 딱딱합니다. 지금 실제로 겪고 있는 어려움을 말할 때는 I'm having a hard time + 동사-ing(to부정사 아님!)를 쓰면 훨씬 생생합니다.",
            examples = listOf(
                Example(
                    en = "I'm having a hard time keeping up with all the messages since I got back from vacation. Give me until this afternoon, and I'll make sure to get back to everyone.",
                    ko = "휴가에서 돌아온 뒤로 밀린 메시지를 다 따라가느라 애를 먹고 있어. 오늘 오후까지만 시간을 주면 모두에게 빠짐없이 답장할게.",
                ),
                Example(
                    en = "I'm having a hard time choosing between the two job offers because both have clear pros and cons. I'm going to talk it over with my mentor before making the final call.",
                    ko = "두 곳 다 장단점이 뚜렷해서 합격 오퍼 중에 고르기가 정말 어렵네. 최종 결정을 내리기 전에 멘토랑 상의해 보려고.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "어순 전환",
            template = "I'm not sure if ___.",
            meaningKo = "'~인지 잘 모르겠어'를 간접의문문 어순(if + 주어 + 동사)으로 정확히 말하는 패턴입니다.",
            originKo = "그 사람이 내일 모임에 올 수 있을지 잘 모르겠어. 아직 확인 문자를 못 받아서, 저녁 전에 한 번 더 물어봐야 할 것 같아.",
            originEn = "I'm not sure if he'll be able to make it to tomorrow's meetup. I haven't heard back from him yet, so I'll probably shoot him another text before dinner.",
            commonMistakeEn = "I don't know can he come to tomorrow meeting. I didn't get message so I will ask again.",
            lectureNoteKo = "한국인이 말할 때 가장 많이 무너지는 문법이 간접의문문 어순입니다! if 뒤에는 절대 'can he / is it'처럼 도치하지 말고, 반드시 평서문 순서인 'if + 주어 + 동사(if he'll be able to)'로 이어가야 합니다.",
            examples = listOf(
                Example(
                    en = "I'm not sure if this jacket goes well with these pants, or if the colors clash too much. Let me try on the darker one real quick and see which looks better.",
                    ko = "이 재킷이 이 바지랑 잘 어울리는지, 아니면 색이 너무 튀는지 잘 모르겠어. 어두운 색으로 얼른 입어보고 어느 게 나은지 봐야겠다.",
                ),
                Example(
                    en = "I'm not sure if we have enough time to grab a sit-down lunch before the next session starts. Maybe we should just pick up some sandwiches to go and eat on the way.",
                    ko = "다음 세션 시작 전에 앉아서 점심 먹을 시간이 충분할지 잘 모르겠어. 그냥 샌드위치 포장해서 가는 길에 먹는 게 나을 수도 있겠다.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "시제·조동사",
            template = "I didn't mean to ___.",
            meaningKo = "'일부러 ~하려던 건 아니었는데'라고 의도를 해명하며 상황을 수습하는 표현입니다.",
            originKo = "네 말을 중간에 끊으려던 건 아니었는데, 중요한 포인트가 떠올라서 나도 모르게 말이 먼저 나갔어. 미안해, 아까 하던 얘기 계속해 줘.",
            originEn = "I didn't mean to cut you off like that, I just didn't want to lose my train of thought. I'm really sorry—please go ahead and finish what you were saying.",
            commonMistakeEn = "I didn't try to stop your speaking on purpose, just an important thing came up in my head.",
            lectureNoteKo = "'일부러 그런 게 아니다'를 on purpose로 길게 늘이지 마세요! I didn't mean to + 동사원형 한 마디면 '그럴 의도가 아니었다'는 깔끔한 사과가 되고, 뒷문장에 바로 상황을 이어 설명하기 좋습니다.",
            examples = listOf(
                Example(
                    en = "I didn't mean to leave you hanging all afternoon, my phone died right after I left the office. As soon as I got home and plugged it in, I saw your missed calls.",
                    ko = "오후 내내 연락 안 받고 기다리게 하려던 건 아니었는데, 사무실 나오자마자 폰 배터리가 나가버렸어. 집에 와서 충전하자마자 부재중 전화를 봤어.",
                ),
                Example(
                    en = "I didn't mean to put you on the spot in front of the whole team earlier. I honestly thought you already had those numbers ready, so I'll give you a heads-up next time.",
                    ko = "아까 팀 전체 앞에서 너를 난처하게 만들려던 건 아니었어. 그 숫자가 이미 준비된 줄 알았거든, 다음부턴 미리 귀띔해 줄게.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "긴 문장 연결",
            template = "I was about to ___.",
            meaningKo = "'마침 막 ~하려던 참이었는데'라고 타이밍이 겹친 상황을 생생하게 연결하는 표현입니다.",
            originKo = "마침 너한테 전화하려던 참이었는데 네가 먼저 연락했네! 마침 근처에 나와 있는데 시간 괜찮으면 잠깐 얼굴이나 볼래?",
            originEn = "I was about to call you, and then your text popped up out of nowhere! I actually happen to be in your neighborhood right now, so want to grab a quick bite?",
            commonMistakeEn = "I almost called you, and you contacted me first! I am near your area so let's see face.",
            lectureNoteKo = "almost는 '하마터면 ~할 뻔했다(위험·실수)'에 주로 쓰고, '막 ~하려던 참이었다'는 반드시 be about to를 씁니다. 또 '얼굴 보자'를 see face로 직역하지 말고 catch up / grab a bite로 말하세요!",
            examples = listOf(
                Example(
                    en = "I was about to head out the door when it suddenly started pouring rain outside. I had to run back upstairs to grab my umbrella and ended up missing the bus.",
                    ko = "막 현관문을 나서려던 참에 갑자기 밖에서 비가 쏟아지기 시작했어. 우산 가지러 다시 위층에 뛰어 올라갔다가 결국 버스를 놓쳐버렸지.",
                ),
                Example(
                    en = "I was about to hit send on the email when I spotted a huge typo in the client's name. Catching that at the last second honestly saved me from so much embarrassment.",
                    ko = "이메일 전송 버튼을 막 누르려던 참에 고객사 이름에 엄청난 오타를 발견했어. 마지막 순간에 그걸 잡아낸 덕분에 진짜 큰 망신을 면했어.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "긴 문장 연결",
            template = "By the time ___.",
            meaningKo = "'~할 때쯤에는 이미 ~해 있었다'라는 시간 흐름과 시제 대비를 깔끔하게 묶는 접속 패턴입니다.",
            originKo = "우리가 공항에 도착했을 때쯤엔 이미 탑승 수속 줄이 엄청 길게 늘어서 있었어. 미리 모바일 체크인을 해두지 않았으면 비행기를 놓쳤을 거야.",
            originEn = "By the time we got to the airport, the check-in line was already stretching out the door. If we hadn't checked in on our phones ahead of time, we would've missed our flight.",
            commonMistakeEn = "When we arrived airport, the line was already very long. If we didn't mobile check-in, we missed flight.",
            lectureNoteKo = "단순히 when보다 By the time을 쓰면 '~할 무렵엔 이미 상황이 벌어져 있었다'는 극적인 시간 경과가 살아납니다. 뒤 절에 already를 함께 붙여주면 원어민 스토리텔링 감각이 완성됩니다.",
            examples = listOf(
                Example(
                    en = "By the time I finally got off work, every single decent restaurant in the area had already closed. I just grabbed a quick bowl of noodles from the convenience store instead.",
                    ko = "내가 드디어 퇴근했을 때쯤엔 근처 괜찮은 식당이 이미 다 문을 닫았더라. 그래서 그냥 편의점에서 컵라면 하나 대충 사 먹었어.",
                ),
                Example(
                    en = "By the time we realized we had taken the wrong exit, we were already twenty minutes off course. Luckily, we had left plenty of buffer time, so we still made it before the show.",
                    ko = "우리가 출구를 잘못 빠졌다는 걸 깨달았을 때쯤엔 이미 경로에서 20분이나 벗어나 있었어. 다행히 여유 시간을 넉넉히 잡고 나와서 공연 전엔 겨우 도착했지.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "직역 함정",
            template = "I wish I could've ___.",
            meaningKo = "한국어 '아쉽다'를 영어로 가장 원어민답게 풀어내는 핵심 가정법 표현입니다.",
            originKo = "어제 송별회에 나도 같이 갈 수 있었으면 좋았을 텐데 너무 아쉽다. 출장 일정만 안 겹쳤어도 무조건 참석했을 텐데 말이야.",
            originEn = "I wish I could've made it to the farewell party last night, I'm really bummed I missed it. If my business trip hadn't overlapped, I definitely would've been there.",
            commonMistakeEn = "It is very pity that I couldn't go to the party yesterday. If no business trip, I went.",
            lectureNoteKo = "한국어 '아쉽다'는 영어에 1:1 단어가 없어서 한국인이 가장 막히는 표현입니다. 'It is a pity'는 낡은 표현이고, 실제 미국인은 I wish I could've + p.p. 또는 I'm bummed that~으로 아쉬움을 표현합니다.",
            examples = listOf(
                Example(
                    en = "I wish I could've stayed a couple more days in Tokyo because there were still so many spots I wanted to visit. I'm already planning to go back sometime next spring.",
                    ko = "아직 가보고 싶은 곳이 너무 많아서 도쿄에 이틀만 더 머물 수 있었으면 좋았을 텐데 아쉽다. 벌써 내년 봄쯤에 다시 갈 계획을 세우고 있어.",
                ),
                Example(
                    en = "I wish I could've caught the live concert with you guys, especially since everyone said the energy was unreal. At least you sent me a few clips so I got to feel the vibe.",
                    ko = "다들 현장 분위기가 미쳤다고 해서 너희랑 같이 라이브 콘서트 볼 수 있었으면 좋았을 텐데 아쉽네. 그래도 영상 몇 개 보내줘서 느낌은 좀 받았어.",
                ),
            ),
        ),
        LectureCardSpec(
            trapCategory = "시제·조동사",
            template = "I might as well ___.",
            meaningKo = "'이왕 이렇게 된 거 차라리 ~하는 게 낫겠다'라고 현실적인 선택을 말할 때 쓰는 표현입니다.",
            originKo = "어차피 퇴근길 교통체증이 너무 심해서 지금 출발해 봐야 꽉 막힐 거야. 이왕 이렇게 된 거 근처에서 저녁부터 먹고 천천히 들어가는 게 낫겠다.",
            originEn = "Traffic is completely gridlocked right now, so leaving early won't get me home any faster. I might as well grab dinner nearby and wait for rush hour to die down.",
            commonMistakeEn = "Anyway traffic jam is very heavy now, so I better eat dinner near here and go home slowly.",
            lectureNoteKo = "한국어 '이왕 이렇게 된 거 ~나 하자'는 직역하기가 정말 까다롭습니다. I might as well + 동사원형을 익혀두면, 앞 문장에 상황을 깔고 뒷문장에 합리적인 대안을 제시하는 2문장 화법이 완벽해집니다.",
            examples = listOf(
                Example(
                    en = "Since I'm already driving right past the outlet mall, I might as well stop by for half an hour. I've been needing a new pair of running shoes anyway.",
                    ko = "어차피 아울렛 바로 앞을 지나가는 길인데, 이왕 온 거 30분만 들렀다 가는 게 낫겠다. 안 그래도 새 러닝화가 한 켤레 필요했거든.",
                ),
                Example(
                    en = "My afternoon meeting just got pushed to tomorrow, so I might as well wrap up this slide deck right now. That way I can leave on time and enjoy my evening.",
                    ko = "오후 회의가 내일로 미뤄졌으니, 이왕 시간 난 거 지금 이 발표 자료를 끝내 버리는 게 낫겠다. 그래야 제시간에 퇴근해서 저녁을 편하게 즐기지.",
                ),
            ),
        ),
    )

    /**
     * Installs all curated lecture cards that are not already present (checked by fuzzy template
     * similarity) and refreshes today's 10-pattern deck so learners can practice immediately.
     */
    suspend fun installIntoDb(db: AppDatabase): Int {
        val existingTemplates = db.patterns().templates()
        val now = System.currentTimeMillis()
        val toInsert = ArrayList<Pattern>()
        var offsetMs = 0L
        for (spec in CARDS) {
            if (UtteranceFilter.isNearDuplicatePattern(spec.template, existingTemplates)) continue
            toInsert.add(
                Pattern(
                    template = spec.template,
                    meaningKo = spec.meaningKo,
                    originKo = spec.originKo,
                    originEn = spec.originEn,
                    examplesJson = spec.examples.toJson(),
                    createdAt = now - offsetMs,
                    dueAt = now,
                    frequency = 2,
                    commonMistakeEn = spec.commonMistakeEn,
                    lectureNoteKo = spec.lectureNoteKo,
                    trapCategory = spec.trapCategory,
                ),
            )
            offsetMs += 1_000L
        }
        if (toInsert.isEmpty()) return 0
        val inserted = db.patterns().insertAll(toInsert).count { it != -1L }
        if (inserted > 0) {
            DailyDeckManager.loadOrCreateToday(db)
        }
        return inserted
    }
}
