# Let Talk onboarding tour (coach marks) — shared spec

The industry name is a **product tour** (also called an onboarding tour, a walkthrough or
**coach marks**). It is a short guided series of **spotlights**: the screen dims, one real control
is highlighted, and a tooltip explains it, with Next / Back / Skip. Ask for "a first-run product
tour with coach marks" in future projects.

Same steps, order and wording on web/desktop, Android and iPhone. Desktop implementation:
`webapp/src/ui/Tour.tsx` + `webapp/src/i18n/tour.ts` on `web/desktop-app` (source of truth for
the strings below).

## When it shows
- Once, after the user's **first sign-in on this device** (after the Let Talk number is picked),
  ~0.6 s after the main screen appears. Never on top of an incoming call.
- Again any time from **Settings › Help › "Show me around"**.
- "Seen" is stored **locally per user** (`lettalk.tourSeen.v1.<userId>`; Android SharedPreferences,
  iOS UserDefaults with the same key). No server change. (profiles.settings is the iPhone app's
  own settings blob, so the tour does not write there.)

## Steps (target = the real control to spotlight)
| # | id | Target | Notes |
|---|---|---|---|
| 1 | `chats` | Chats tab | |
| 2 | `call` | Calls tab | Phone: the Calls tab; it explains starting calls from chats/contacts |
| 3 | `subtitles` | none (centered card) | Shows a small sample subtitle: “¿Dónde nos vemos?” → “Where should we meet?” |
| 4 | `contacts` | Contacts tab | |
| 5 | `invite` | "My Let Talk Number" card (desktop welcome pane); fallback Contacts tab | iPhone/Android: the My QR / share-number button |
| 6 | `settings` | Settings tab | |
| 7 | `group` | "New group call" button; fallback Contacts tab | **Only when group calls are enabled** |

If a target isn't on screen, fall back as listed, else show the card centered.

## Behaviour
- Dim everything except the target (rounded cut-out + yellow outline). Tooltip beside the
  target on the side with the most room, with an arrow; centered card when there's no target.
- Buttons: **Skip** (left/leading), **Back** (from step 2), **Next**; last step shows **Got it**.
  Step counter ("2 of 7") and progress dots.
- Skip, Got it, Esc / system Back all end the tour and mark it seen.
- **Accessibility:** tooltip is a modal dialog (title + body announced); focus moves to Next on
  each step; Tab cycles inside the tooltip; ←/→ move between steps (mirrored in RTL); VoiceOver /
  TalkBack read "Step 2 of 7, Calls, …". Targets keep at least 44×44 pt.
- **Reduced motion:** no sliding/scaling; switch steps instantly.
- **RTL (Arabic):** layout mirrors; tooltip placement uses leading/trailing.
- Taps on the dimmed area do nothing (no accidental navigation); taps on the target do nothing
  during the tour.

## Strings (12 languages)
Buttons: next / back / skip / done, counter `{0} of {1}`, Settings entry `showMe`, page `help`.

### `en`
- **chats** — Chats: Messages arrive in your language automatically. Tap “Show Original” to see what they typed.
- **call** — Calls: Start a voice or video call from any chat or contact.
- **subtitles** — Live subtitles: During a call you see subtitles in your language and hear the translation in their chosen voice.
- **contacts** — Contacts: Add people by Let Talk number or email, or share your QR code.
- **invite** — Invite someone: Both people need Let Talk. Share your Let Talk number so friends can find you.
- **settings** — Language & voice: Pick your language and the voice others hear in Settings.
- **group** — Group calls: Call up to 4 people at once: tap “New group call” in Contacts.
- buttons — Next: Next · Back: Back · Skip: Skip · Done: Got it · Counter: {0} of {1} · Show me around: Show me around · Help: Help

### `es`
- **chats** — Chats: Los mensajes llegan en tu idioma automáticamente. Toca «Mostrar original» para ver lo que escribieron.
- **call** — Llamadas: Inicia una llamada de voz o video desde cualquier chat o contacto.
- **subtitles** — Subtítulos en vivo: Durante una llamada ves subtítulos en tu idioma y oyes la traducción con la voz que eligió la otra persona.
- **contacts** — Contactos: Agrega personas por número de Let Talk o correo, o comparte tu código QR.
- **invite** — Invita a alguien: Ambas personas necesitan Let Talk. Comparte tu número de Let Talk para que tus amigos te encuentren.
- **settings** — Idioma y voz: Elige tu idioma y la voz que oyen los demás en Ajustes.
- **group** — Llamadas grupales: Llama hasta a 4 personas a la vez: toca «Nueva llamada grupal» en Contactos.
- buttons — Next: Siguiente · Back: Atrás · Skip: Omitir · Done: Entendido · Counter: {0} de {1} · Show me around: Muéstrame cómo funciona · Help: Ayuda

### `fr`
- **chats** — Discussions: Les messages arrivent automatiquement dans votre langue. Touchez « Afficher l’original » pour voir le texte écrit.
- **call** — Appels: Lancez un appel vocal ou vidéo depuis une discussion ou un contact.
- **subtitles** — Sous-titres en direct: Pendant un appel, vous voyez des sous-titres dans votre langue et entendez la traduction avec la voix choisie par l’autre personne.
- **contacts** — Contacts: Ajoutez des personnes par numéro Let Talk ou e-mail, ou partagez votre code QR.
- **invite** — Inviter quelqu’un: Les deux personnes ont besoin de Let Talk. Partagez votre numéro Let Talk pour qu’on vous trouve.
- **settings** — Langue et voix: Choisissez votre langue et la voix que les autres entendent dans Réglages.
- **group** — Appels de groupe: Appelez jusqu’à 4 personnes : touchez « Nouvel appel de groupe » dans Contacts.
- buttons — Next: Suivant · Back: Retour · Skip: Passer · Done: Compris · Counter: {0} sur {1} · Show me around: Faire le tour · Help: Aide

### `de`
- **chats** — Chats: Nachrichten kommen automatisch in deiner Sprache an. Tippe auf „Original anzeigen“, um den Originaltext zu sehen.
- **call** — Anrufe: Starte einen Sprach- oder Videoanruf aus jedem Chat oder Kontakt.
- **subtitles** — Live-Untertitel: Während eines Anrufs siehst du Untertitel in deiner Sprache und hörst die Übersetzung in der gewählten Stimme der anderen Person.
- **contacts** — Kontakte: Füge Personen per Let Talk-Nummer oder E-Mail hinzu oder teile deinen QR-Code.
- **invite** — Jemanden einladen: Beide brauchen Let Talk. Teile deine Let Talk-Nummer, damit Freunde dich finden.
- **settings** — Sprache & Stimme: Wähle in den Einstellungen deine Sprache und die Stimme, die andere hören.
- **group** — Gruppenanrufe: Rufe bis zu 4 Personen gleichzeitig an: Tippe in Kontakte auf „Neuer Gruppenanruf“.
- buttons — Next: Weiter · Back: Zurück · Skip: Überspringen · Done: Verstanden · Counter: {0} von {1} · Show me around: Rundgang starten · Help: Hilfe

### `it`
- **chats** — Chat: I messaggi arrivano automaticamente nella tua lingua. Tocca «Mostra originale» per vedere il testo scritto.
- **call** — Chiamate: Avvia una chiamata vocale o video da qualsiasi chat o contatto.
- **subtitles** — Sottotitoli dal vivo: Durante una chiamata vedi i sottotitoli nella tua lingua e senti la traduzione con la voce scelta dall’altra persona.
- **contacts** — Contatti: Aggiungi persone con il numero Let Talk o l’email, oppure condividi il tuo codice QR.
- **invite** — Invita qualcuno: Servono entrambi Let Talk. Condividi il tuo numero Let Talk per farti trovare.
- **settings** — Lingua e voce: Scegli la tua lingua e la voce che sentono gli altri in Impostazioni.
- **group** — Chiamate di gruppo: Chiama fino a 4 persone: tocca «Nuova chiamata di gruppo» in Contatti.
- buttons — Next: Avanti · Back: Indietro · Skip: Salta · Done: Ho capito · Counter: {0} di {1} · Show me around: Fammi vedere · Help: Aiuto

### `pt`
- **chats** — Conversas: As mensagens chegam no seu idioma automaticamente. Toque em “Mostrar original” para ver o que foi escrito.
- **call** — Chamadas: Comece uma chamada de voz ou vídeo de qualquer conversa ou contato.
- **subtitles** — Legendas ao vivo: Durante a chamada você vê legendas no seu idioma e ouve a tradução na voz escolhida pela outra pessoa.
- **contacts** — Contatos: Adicione pessoas pelo número Let Talk ou e-mail, ou compartilhe seu QR code.
- **invite** — Convide alguém: As duas pessoas precisam do Let Talk. Compartilhe seu número Let Talk para seus amigos te acharem.
- **settings** — Idioma e voz: Escolha seu idioma e a voz que os outros ouvem em Ajustes.
- **group** — Chamadas em grupo: Ligue para até 4 pessoas: toque em “Nova chamada em grupo” em Contatos.
- buttons — Next: Próximo · Back: Voltar · Skip: Pular · Done: Entendi · Counter: {0} de {1} · Show me around: Mostrar como funciona · Help: Ajuda

### `ru`
- **chats** — Чаты: Сообщения автоматически приходят на вашем языке. Нажмите «Показать оригинал», чтобы увидеть исходный текст.
- **call** — Звонки: Начните голосовой или видеозвонок из любого чата или контакта.
- **subtitles** — Субтитры в реальном времени: Во время звонка вы видите субтитры на своём языке и слышите перевод голосом, который выбрал собеседник.
- **contacts** — Контакты: Добавляйте людей по номеру Let Talk или e-mail либо поделитесь своим QR-кодом.
- **invite** — Пригласите кого-нибудь: Let Talk нужен обоим. Поделитесь своим номером Let Talk, чтобы друзья вас нашли.
- **settings** — Язык и голос: Выберите язык и голос, который слышат другие, в Настройках.
- **group** — Групповые звонки: Звоните до 4 человек сразу: нажмите «Новый групповой звонок» в Контактах.
- buttons — Next: Далее · Back: Назад · Skip: Пропустить · Done: Понятно · Counter: {0} из {1} · Show me around: Показать, как всё работает · Help: Помощь

### `ja`
- **chats** — チャット: メッセージは自動であなたの言語に翻訳されます。「原文を表示」で元の文章を確認できます。
- **call** — 通話: チャットや連絡先から音声通話・ビデオ通話を開始できます。
- **subtitles** — ライブ字幕: 通話中はあなたの言語で字幕が表示され、相手が選んだ声で翻訳が読み上げられます。
- **contacts** — 連絡先: Let Talk番号やメールで追加するか、QRコードを共有しましょう。
- **invite** — 友だちを招待: お互いにLet Talkが必要です。Let Talk番号を共有して見つけてもらいましょう。
- **settings** — 言語と声: 設定で自分の言語と、相手に聞こえる声を選べます。
- **group** — グループ通話: 最大4人で通話できます。連絡先の「新しいグループ通話」をタップ。
- buttons — Next: 次へ · Back: 戻る · Skip: スキップ · Done: OK · Counter: {0}/{1} · Show me around: 使い方を見る · Help: ヘルプ

### `ko`
- **chats** — 채팅: 메시지가 자동으로 내 언어로 도착해요. ‘원문 보기’를 누르면 원래 내용을 볼 수 있어요.
- **call** — 통화: 채팅이나 연락처에서 음성 또는 영상 통화를 시작하세요.
- **subtitles** — 실시간 자막: 통화 중에는 내 언어로 자막이 보이고, 상대가 고른 목소리로 번역이 들려요.
- **contacts** — 연락처: Let Talk 번호나 이메일로 추가하거나 내 QR 코드를 공유하세요.
- **invite** — 초대하기: 두 사람 모두 Let Talk가 필요해요. 내 Let Talk 번호를 공유해 친구가 찾을 수 있게 하세요.
- **settings** — 언어 및 목소리: 설정에서 내 언어와 상대에게 들리는 목소리를 고르세요.
- **group** — 그룹 통화: 최대 4명과 함께 통화해요. 연락처에서 ‘새 그룹 통화’를 누르세요.
- buttons — Next: 다음 · Back: 이전 · Skip: 건너뛰기 · Done: 확인 · Counter: {0}/{1} · Show me around: 둘러보기 · Help: 도움말

### `zh`
- **chats** — 聊天: 消息会自动翻译成你的语言。点按“显示原文”可查看对方输入的内容。
- **call** — 通话: 在任何聊天或联系人中发起语音或视频通话。
- **subtitles** — 实时字幕: 通话时你会看到你的语言的字幕，并听到用对方所选声音朗读的翻译。
- **contacts** — 联系人: 通过 Let Talk 号码或邮箱添加联系人，或分享你的二维码。
- **invite** — 邀请朋友: 双方都需要 Let Talk。分享你的 Let Talk 号码，让朋友找到你。
- **settings** — 语言和声音: 在设置中选择你的语言以及别人听到的声音。
- **group** — 群组通话: 最多 4 人同时通话：在联系人中点按“新建群组通话”。
- buttons — Next: 下一步 · Back: 上一步 · Skip: 跳过 · Done: 知道了 · Counter: {0}/{1} · Show me around: 带我看看 · Help: 帮助

### `ar`
- **chats** — المحادثات: تصلك الرسائل بلغتك تلقائيًا. اضغط «عرض الأصل» لرؤية ما كتبوه.
- **call** — المكالمات: ابدأ مكالمة صوتية أو مكالمة فيديو من أي محادثة أو جهة اتصال.
- **subtitles** — ترجمة مباشرة: أثناء المكالمة ترى ترجمة نصية بلغتك وتسمع الترجمة بالصوت الذي اختاره الطرف الآخر.
- **contacts** — جهات الاتصال: أضف الأشخاص برقم Let Talk أو البريد الإلكتروني، أو شارك رمز QR الخاص بك.
- **invite** — ادعُ شخصًا: يحتاج الطرفان إلى Let Talk. شارك رقمك في Let Talk ليجدك أصدقاؤك.
- **settings** — اللغة والصوت: اختر لغتك والصوت الذي يسمعه الآخرون من الإعدادات.
- **group** — مكالمات جماعية: اتصل بما يصل إلى 4 أشخاص معًا: اضغط «مكالمة جماعية جديدة» في جهات الاتصال.
- buttons — Next: التالي · Back: السابق · Skip: تخطي · Done: فهمت · Counter: {0} من {1} · Show me around: أرني كيف يعمل · Help: المساعدة

### `hi`
- **chats** — चैट: संदेश अपने-आप आपकी भाषा में आते हैं। लिखा हुआ मूल पाठ देखने के लिए “मूल दिखाएँ” पर टैप करें।
- **call** — कॉल: किसी भी चैट या संपर्क से वॉइस या वीडियो कॉल शुरू करें।
- **subtitles** — लाइव सबटाइटल: कॉल के दौरान आपको अपनी भाषा में सबटाइटल दिखते हैं और सामने वाले की चुनी आवाज़ में अनुवाद सुनाई देता है।
- **contacts** — संपर्क: Let Talk नंबर या ईमेल से लोगों को जोड़ें, या अपना QR कोड शेयर करें।
- **invite** — किसी को आमंत्रित करें: दोनों को Let Talk चाहिए। अपना Let Talk नंबर शेयर करें ताकि दोस्त आपको ढूँढ सकें।
- **settings** — भाषा और आवाज़: सेटिंग्स में अपनी भाषा और दूसरों को सुनाई देने वाली आवाज़ चुनें।
- **group** — ग्रुप कॉल: एक साथ 4 लोगों तक कॉल करें: संपर्क में “नई ग्रुप कॉल” पर टैप करें।
- buttons — Next: आगे · Back: पीछे · Skip: छोड़ें · Done: समझ गया · Counter: {1} में से {0} · Show me around: मुझे दिखाएँ · Help: सहायता
