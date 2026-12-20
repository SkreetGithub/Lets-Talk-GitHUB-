// First-run product tour (coach marks) — wording shared with Android and iPhone via
// docs/ONBOARDING_TOUR_SPEC.md. Keys: step id → [title, body]. 12 Let Talk languages.

export type TourKey = "chats" | "call" | "subtitles" | "contacts" | "invite" | "settings" | "group";

interface TourStrings {
  steps: Record<TourKey, [string, string]>;
  next: string; back: string; skip: string; done: string; of: string; showMe: string; help: string;
}

export const TOUR: Record<string, TourStrings> = {
  en: {
    steps: {
      chats: ["Chats", "Messages arrive in your language automatically. Tap “Show Original” to see what they typed."],
      call: ["Calls", "Start a voice or video call from any chat or contact."],
      subtitles: ["Live subtitles", "During a call you see subtitles in your language and hear the translation in their chosen voice."],
      contacts: ["Contacts", "Add people by Let Talk number or email, or share your QR code."],
      invite: ["Invite someone", "Both people need Let Talk. Share your Let Talk number so friends can find you."],
      settings: ["Language & voice", "Pick your language and the voice others hear in Settings."],
      group: ["Group calls", "Call up to 4 people at once: tap “New group call” in Contacts."],
    },
    next: "Next", back: "Back", skip: "Skip", done: "Got it", of: "{0} of {1}", showMe: "Show me around", help: "Help",
  },
  es: {
    steps: {
      chats: ["Chats", "Los mensajes llegan en tu idioma automáticamente. Toca «Mostrar original» para ver lo que escribieron."],
      call: ["Llamadas", "Inicia una llamada de voz o video desde cualquier chat o contacto."],
      subtitles: ["Subtítulos en vivo", "Durante una llamada ves subtítulos en tu idioma y oyes la traducción con la voz que eligió la otra persona."],
      contacts: ["Contactos", "Agrega personas por número de Let Talk o correo, o comparte tu código QR."],
      invite: ["Invita a alguien", "Ambas personas necesitan Let Talk. Comparte tu número de Let Talk para que tus amigos te encuentren."],
      settings: ["Idioma y voz", "Elige tu idioma y la voz que oyen los demás en Ajustes."],
      group: ["Llamadas grupales", "Llama hasta a 4 personas a la vez: toca «Nueva llamada grupal» en Contactos."],
    },
    next: "Siguiente", back: "Atrás", skip: "Omitir", done: "Entendido", of: "{0} de {1}", showMe: "Muéstrame cómo funciona", help: "Ayuda",
  },
  fr: {
    steps: {
      chats: ["Discussions", "Les messages arrivent automatiquement dans votre langue. Touchez « Afficher l’original » pour voir le texte écrit."],
      call: ["Appels", "Lancez un appel vocal ou vidéo depuis une discussion ou un contact."],
      subtitles: ["Sous-titres en direct", "Pendant un appel, vous voyez des sous-titres dans votre langue et entendez la traduction avec la voix choisie par l’autre personne."],
      contacts: ["Contacts", "Ajoutez des personnes par numéro Let Talk ou e-mail, ou partagez votre code QR."],
      invite: ["Inviter quelqu’un", "Les deux personnes ont besoin de Let Talk. Partagez votre numéro Let Talk pour qu’on vous trouve."],
      settings: ["Langue et voix", "Choisissez votre langue et la voix que les autres entendent dans Réglages."],
      group: ["Appels de groupe", "Appelez jusqu’à 4 personnes : touchez « Nouvel appel de groupe » dans Contacts."],
    },
    next: "Suivant", back: "Retour", skip: "Passer", done: "Compris", of: "{0} sur {1}", showMe: "Faire le tour", help: "Aide",
  },
  de: {
    steps: {
      chats: ["Chats", "Nachrichten kommen automatisch in deiner Sprache an. Tippe auf „Original anzeigen“, um den Originaltext zu sehen."],
      call: ["Anrufe", "Starte einen Sprach- oder Videoanruf aus jedem Chat oder Kontakt."],
      subtitles: ["Live-Untertitel", "Während eines Anrufs siehst du Untertitel in deiner Sprache und hörst die Übersetzung in der gewählten Stimme der anderen Person."],
      contacts: ["Kontakte", "Füge Personen per Let Talk-Nummer oder E-Mail hinzu oder teile deinen QR-Code."],
      invite: ["Jemanden einladen", "Beide brauchen Let Talk. Teile deine Let Talk-Nummer, damit Freunde dich finden."],
      settings: ["Sprache & Stimme", "Wähle in den Einstellungen deine Sprache und die Stimme, die andere hören."],
      group: ["Gruppenanrufe", "Rufe bis zu 4 Personen gleichzeitig an: Tippe in Kontakte auf „Neuer Gruppenanruf“."],
    },
    next: "Weiter", back: "Zurück", skip: "Überspringen", done: "Verstanden", of: "{0} von {1}", showMe: "Rundgang starten", help: "Hilfe",
  },
  it: {
    steps: {
      chats: ["Chat", "I messaggi arrivano automaticamente nella tua lingua. Tocca «Mostra originale» per vedere il testo scritto."],
      call: ["Chiamate", "Avvia una chiamata vocale o video da qualsiasi chat o contatto."],
      subtitles: ["Sottotitoli dal vivo", "Durante una chiamata vedi i sottotitoli nella tua lingua e senti la traduzione con la voce scelta dall’altra persona."],
      contacts: ["Contatti", "Aggiungi persone con il numero Let Talk o l’email, oppure condividi il tuo codice QR."],
      invite: ["Invita qualcuno", "Servono entrambi Let Talk. Condividi il tuo numero Let Talk per farti trovare."],
      settings: ["Lingua e voce", "Scegli la tua lingua e la voce che sentono gli altri in Impostazioni."],
      group: ["Chiamate di gruppo", "Chiama fino a 4 persone: tocca «Nuova chiamata di gruppo» in Contatti."],
    },
    next: "Avanti", back: "Indietro", skip: "Salta", done: "Ho capito", of: "{0} di {1}", showMe: "Fammi vedere", help: "Aiuto",
  },
  pt: {
    steps: {
      chats: ["Conversas", "As mensagens chegam no seu idioma automaticamente. Toque em “Mostrar original” para ver o que foi escrito."],
      call: ["Chamadas", "Comece uma chamada de voz ou vídeo de qualquer conversa ou contato."],
      subtitles: ["Legendas ao vivo", "Durante a chamada você vê legendas no seu idioma e ouve a tradução na voz escolhida pela outra pessoa."],
      contacts: ["Contatos", "Adicione pessoas pelo número Let Talk ou e-mail, ou compartilhe seu QR code."],
      invite: ["Convide alguém", "As duas pessoas precisam do Let Talk. Compartilhe seu número Let Talk para seus amigos te acharem."],
      settings: ["Idioma e voz", "Escolha seu idioma e a voz que os outros ouvem em Ajustes."],
      group: ["Chamadas em grupo", "Ligue para até 4 pessoas: toque em “Nova chamada em grupo” em Contatos."],
    },
    next: "Próximo", back: "Voltar", skip: "Pular", done: "Entendi", of: "{0} de {1}", showMe: "Mostrar como funciona", help: "Ajuda",
  },
  ru: {
    steps: {
      chats: ["Чаты", "Сообщения автоматически приходят на вашем языке. Нажмите «Показать оригинал», чтобы увидеть исходный текст."],
      call: ["Звонки", "Начните голосовой или видеозвонок из любого чата или контакта."],
      subtitles: ["Субтитры в реальном времени", "Во время звонка вы видите субтитры на своём языке и слышите перевод голосом, который выбрал собеседник."],
      contacts: ["Контакты", "Добавляйте людей по номеру Let Talk или e-mail либо поделитесь своим QR-кодом."],
      invite: ["Пригласите кого-нибудь", "Let Talk нужен обоим. Поделитесь своим номером Let Talk, чтобы друзья вас нашли."],
      settings: ["Язык и голос", "Выберите язык и голос, который слышат другие, в Настройках."],
      group: ["Групповые звонки", "Звоните до 4 человек сразу: нажмите «Новый групповой звонок» в Контактах."],
    },
    next: "Далее", back: "Назад", skip: "Пропустить", done: "Понятно", of: "{0} из {1}", showMe: "Показать, как всё работает", help: "Помощь",
  },
  ja: {
    steps: {
      chats: ["チャット", "メッセージは自動であなたの言語に翻訳されます。「原文を表示」で元の文章を確認できます。"],
      call: ["通話", "チャットや連絡先から音声通話・ビデオ通話を開始できます。"],
      subtitles: ["ライブ字幕", "通話中はあなたの言語で字幕が表示され、相手が選んだ声で翻訳が読み上げられます。"],
      contacts: ["連絡先", "Let Talk番号やメールで追加するか、QRコードを共有しましょう。"],
      invite: ["友だちを招待", "お互いにLet Talkが必要です。Let Talk番号を共有して見つけてもらいましょう。"],
      settings: ["言語と声", "設定で自分の言語と、相手に聞こえる声を選べます。"],
      group: ["グループ通話", "最大4人で通話できます。連絡先の「新しいグループ通話」をタップ。"],
    },
    next: "次へ", back: "戻る", skip: "スキップ", done: "OK", of: "{0}/{1}", showMe: "使い方を見る", help: "ヘルプ",
  },
  ko: {
    steps: {
      chats: ["채팅", "메시지가 자동으로 내 언어로 도착해요. ‘원문 보기’를 누르면 원래 내용을 볼 수 있어요."],
      call: ["통화", "채팅이나 연락처에서 음성 또는 영상 통화를 시작하세요."],
      subtitles: ["실시간 자막", "통화 중에는 내 언어로 자막이 보이고, 상대가 고른 목소리로 번역이 들려요."],
      contacts: ["연락처", "Let Talk 번호나 이메일로 추가하거나 내 QR 코드를 공유하세요."],
      invite: ["초대하기", "두 사람 모두 Let Talk가 필요해요. 내 Let Talk 번호를 공유해 친구가 찾을 수 있게 하세요."],
      settings: ["언어 및 목소리", "설정에서 내 언어와 상대에게 들리는 목소리를 고르세요."],
      group: ["그룹 통화", "최대 4명과 함께 통화해요. 연락처에서 ‘새 그룹 통화’를 누르세요."],
    },
    next: "다음", back: "이전", skip: "건너뛰기", done: "확인", of: "{0}/{1}", showMe: "둘러보기", help: "도움말",
  },
  zh: {
    steps: {
      chats: ["聊天", "消息会自动翻译成你的语言。点按“显示原文”可查看对方输入的内容。"],
      call: ["通话", "在任何聊天或联系人中发起语音或视频通话。"],
      subtitles: ["实时字幕", "通话时你会看到你的语言的字幕，并听到用对方所选声音朗读的翻译。"],
      contacts: ["联系人", "通过 Let Talk 号码或邮箱添加联系人，或分享你的二维码。"],
      invite: ["邀请朋友", "双方都需要 Let Talk。分享你的 Let Talk 号码，让朋友找到你。"],
      settings: ["语言和声音", "在设置中选择你的语言以及别人听到的声音。"],
      group: ["群组通话", "最多 4 人同时通话：在联系人中点按“新建群组通话”。"],
    },
    next: "下一步", back: "上一步", skip: "跳过", done: "知道了", of: "{0}/{1}", showMe: "带我看看", help: "帮助",
  },
  ar: {
    steps: {
      chats: ["المحادثات", "تصلك الرسائل بلغتك تلقائيًا. اضغط «عرض الأصل» لرؤية ما كتبوه."],
      call: ["المكالمات", "ابدأ مكالمة صوتية أو مكالمة فيديو من أي محادثة أو جهة اتصال."],
      subtitles: ["ترجمة مباشرة", "أثناء المكالمة ترى ترجمة نصية بلغتك وتسمع الترجمة بالصوت الذي اختاره الطرف الآخر."],
      contacts: ["جهات الاتصال", "أضف الأشخاص برقم Let Talk أو البريد الإلكتروني، أو شارك رمز QR الخاص بك."],
      invite: ["ادعُ شخصًا", "يحتاج الطرفان إلى Let Talk. شارك رقمك في Let Talk ليجدك أصدقاؤك."],
      settings: ["اللغة والصوت", "اختر لغتك والصوت الذي يسمعه الآخرون من الإعدادات."],
      group: ["مكالمات جماعية", "اتصل بما يصل إلى 4 أشخاص معًا: اضغط «مكالمة جماعية جديدة» في جهات الاتصال."],
    },
    next: "التالي", back: "السابق", skip: "تخطي", done: "فهمت", of: "{0} من {1}", showMe: "أرني كيف يعمل", help: "المساعدة",
  },
  hi: {
    steps: {
      chats: ["चैट", "संदेश अपने-आप आपकी भाषा में आते हैं। लिखा हुआ मूल पाठ देखने के लिए “मूल दिखाएँ” पर टैप करें।"],
      call: ["कॉल", "किसी भी चैट या संपर्क से वॉइस या वीडियो कॉल शुरू करें।"],
      subtitles: ["लाइव सबटाइटल", "कॉल के दौरान आपको अपनी भाषा में सबटाइटल दिखते हैं और सामने वाले की चुनी आवाज़ में अनुवाद सुनाई देता है।"],
      contacts: ["संपर्क", "Let Talk नंबर या ईमेल से लोगों को जोड़ें, या अपना QR कोड शेयर करें।"],
      invite: ["किसी को आमंत्रित करें", "दोनों को Let Talk चाहिए। अपना Let Talk नंबर शेयर करें ताकि दोस्त आपको ढूँढ सकें।"],
      settings: ["भाषा और आवाज़", "सेटिंग्स में अपनी भाषा और दूसरों को सुनाई देने वाली आवाज़ चुनें।"],
      group: ["ग्रुप कॉल", "एक साथ 4 लोगों तक कॉल करें: संपर्क में “नई ग्रुप कॉल” पर टैप करें।"],
    },
    next: "आगे", back: "पीछे", skip: "छोड़ें", done: "समझ गया", of: "{1} में से {0}", showMe: "मुझे दिखाएँ", help: "सहायता",
  },
};

export const tourStrings = (lang: string): TourStrings => TOUR[lang] ?? TOUR.en;
