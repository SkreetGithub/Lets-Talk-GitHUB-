// The few texts only the extension has. Kept here, not in webapp/src/i18n, so the website doesn't carry them.
// Not read by native speakers yet.
export const KEYS = ["store", "need", "open", "allow", "title", "explain", "done", "refused", "none"] as const;
type Texts = Record<(typeof KEYS)[number], string>;

export const strings: Record<string, Texts> = {
  en: {
    store: "Translated calls and messages, right in the side panel of your browser.",
    need: "Let Talk needs your microphone for calls.", open: "Calls ring only while this panel is open.", allow: "Allow",
    title: "Allow your microphone", explain: "Press Allow, then choose Allow again when Chrome asks. You only do this once.",
    done: "All set. You can close this tab and go back to Let Talk.",
    refused: "Chrome is blocking the microphone. Click the icon to the left of the address, allow the microphone, and press Allow again.",
    none: "No microphone was found. Connect one and press Allow again.",
  },
  es: {
    store: "Llamadas y mensajes traducidos, en el panel lateral de tu navegador.",
    need: "Let Talk necesita tu micrófono para las llamadas.", open: "Las llamadas solo suenan mientras este panel está abierto.", allow: "Permitir",
    title: "Permite el uso del micrófono", explain: "Pulsa Permitir y vuelve a elegir Permitir cuando Chrome pregunte. Solo se hace una vez.",
    done: "Listo. Puedes cerrar esta pestaña y volver a Let Talk.",
    refused: "Chrome está bloqueando el micrófono. Haz clic en el icono a la izquierda de la dirección, permite el micrófono y pulsa Permitir otra vez.",
    none: "No se encontró ningún micrófono. Conecta uno y pulsa Permitir otra vez.",
  },
  fr: {
    store: "Appels et messages traduits, dans le panneau latéral de votre navigateur.",
    need: "Let Talk a besoin de votre micro pour les appels.", open: "Les appels ne sonnent que si ce panneau est ouvert.", allow: "Autoriser",
    title: "Autorisez votre micro", explain: "Appuyez sur Autoriser, puis choisissez encore Autoriser quand Chrome le demande. Une seule fois suffit.",
    done: "C'est fait. Vous pouvez fermer cet onglet et revenir à Let Talk.",
    refused: "Chrome bloque le micro. Cliquez sur l'icône à gauche de l'adresse, autorisez le micro, puis appuyez de nouveau sur Autoriser.",
    none: "Aucun micro trouvé. Branchez-en un et appuyez de nouveau sur Autoriser.",
  },
  de: {
    store: "Übersetzte Anrufe und Nachrichten, direkt in der Seitenleiste deines Browsers.",
    need: "Let Talk braucht dein Mikrofon für Anrufe.", open: "Anrufe klingeln nur, solange diese Seitenleiste offen ist.", allow: "Zulassen",
    title: "Mikrofon zulassen", explain: "Drücke auf Zulassen und wähle noch einmal Zulassen, wenn Chrome fragt. Das ist nur einmal nötig.",
    done: "Fertig. Du kannst diesen Tab schließen und zu Let Talk zurückgehen.",
    refused: "Chrome blockiert das Mikrofon. Klicke auf das Symbol links neben der Adresse, erlaube das Mikrofon und drücke noch einmal auf Zulassen.",
    none: "Kein Mikrofon gefunden. Schließe eines an und drücke noch einmal auf Zulassen.",
  },
  it: {
    store: "Chiamate e messaggi tradotti, nel pannello laterale del tuo browser.",
    need: "Let Talk ha bisogno del microfono per le chiamate.", open: "Le chiamate squillano solo quando questo pannello è aperto.", allow: "Consenti",
    title: "Consenti il microfono", explain: "Premi Consenti e scegli di nuovo Consenti quando Chrome lo chiede. Si fa una volta sola.",
    done: "Fatto. Puoi chiudere questa scheda e tornare a Let Talk.",
    refused: "Chrome sta bloccando il microfono. Fai clic sull'icona a sinistra dell'indirizzo, consenti il microfono e premi di nuovo Consenti.",
    none: "Nessun microfono trovato. Collegane uno e premi di nuovo Consenti.",
  },
  pt: {
    store: "Chamadas e mensagens traduzidas, no painel lateral do seu navegador.",
    need: "O Let Talk precisa do seu microfone para as chamadas.", open: "As chamadas só tocam enquanto este painel está aberto.", allow: "Permitir",
    title: "Permita o microfone", explain: "Toque em Permitir e escolha Permitir de novo quando o Chrome perguntar. Só é preciso uma vez.",
    done: "Tudo certo. Você pode fechar esta aba e voltar ao Let Talk.",
    refused: "O Chrome está bloqueando o microfone. Clique no ícone à esquerda do endereço, permita o microfone e toque em Permitir de novo.",
    none: "Nenhum microfone encontrado. Conecte um e toque em Permitir de novo.",
  },
  ru: {
    store: "Звонки и сообщения с переводом прямо в боковой панели браузера.",
    need: "Для звонков Let Talk нужен микрофон.", open: "Звонки слышны, только пока эта панель открыта.", allow: "Разрешить",
    title: "Разрешите доступ к микрофону", explain: "Нажмите «Разрешить», а затем ещё раз «Разрешить», когда спросит Chrome. Это нужно сделать один раз.",
    done: "Готово. Можно закрыть эту вкладку и вернуться в Let Talk.",
    refused: "Chrome блокирует микрофон. Нажмите значок слева от адреса, разрешите микрофон и снова нажмите «Разрешить».",
    none: "Микрофон не найден. Подключите его и снова нажмите «Разрешить».",
  },
  ar: {
    store: "مكالمات ورسائل مترجمة في اللوحة الجانبية لمتصفحك.",
    need: "يحتاج Let Talk إلى الميكروفون لإجراء المكالمات.", open: "ترن المكالمات فقط عندما تكون هذه اللوحة مفتوحة.", allow: "سماح",
    title: "اسمح باستخدام الميكروفون", explain: "اضغط على سماح، ثم اختر سماح مرة أخرى عندما يسألك Chrome. تفعل ذلك مرة واحدة فقط.",
    done: "تم. يمكنك إغلاق علامة التبويب هذه والعودة إلى Let Talk.",
    refused: "يحظر Chrome الميكروفون. انقر على الرمز المجاور للعنوان، واسمح بالميكروفون، ثم اضغط على سماح مرة أخرى.",
    none: "لم يتم العثور على ميكروفون. وصّل واحدًا ثم اضغط على سماح مرة أخرى.",
  },
  hi: {
    store: "अनुवाद के साथ कॉल और मैसेज, सीधे आपके ब्राउज़र के साइड पैनल में।",
    need: "कॉल के लिए Let Talk को आपका माइक्रोफ़ोन चाहिए।", open: "कॉल तभी बजती है जब यह पैनल खुला हो।", allow: "अनुमति दें",
    title: "माइक्रोफ़ोन की अनुमति दें", explain: "अनुमति दें दबाएँ, फिर Chrome के पूछने पर दोबारा अनुमति दें। यह सिर्फ़ एक बार करना है।",
    done: "हो गया। आप यह टैब बंद करके Let Talk पर लौट सकते हैं।",
    refused: "Chrome माइक्रोफ़ोन को रोक रहा है। पते के बाईं ओर के आइकॉन पर क्लिक करें, माइक्रोफ़ोन की अनुमति दें और फिर से अनुमति दें दबाएँ।",
    none: "कोई माइक्रोफ़ोन नहीं मिला। एक जोड़ें और फिर से अनुमति दें दबाएँ।",
  },
  ja: {
    store: "翻訳付きの通話とメッセージを、ブラウザのサイドパネルで。",
    need: "通話にはマイクが必要です。", open: "着信音が鳴るのは、このパネルを開いている間だけです。", allow: "許可",
    title: "マイクを許可してください", explain: "「許可」を押し、Chromeに聞かれたらもう一度「許可」を選んでください。一度だけで済みます。",
    done: "完了しました。このタブを閉じてLet Talkに戻れます。",
    refused: "Chromeがマイクをブロックしています。アドレスの左にあるアイコンをクリックしてマイクを許可し、もう一度「許可」を押してください。",
    none: "マイクが見つかりません。接続してから、もう一度「許可」を押してください。",
  },
  ko: {
    store: "번역되는 통화와 메시지를 브라우저 사이드 패널에서 바로 이용하세요.",
    need: "통화하려면 마이크가 필요합니다.", open: "이 패널이 열려 있을 때만 전화가 울립니다.", allow: "허용",
    title: "마이크를 허용하세요", explain: "허용을 누른 다음 Chrome이 물으면 다시 허용을 선택하세요. 한 번만 하면 됩니다.",
    done: "완료되었습니다. 이 탭을 닫고 Let Talk로 돌아가세요.",
    refused: "Chrome이 마이크를 차단하고 있습니다. 주소 왼쪽의 아이콘을 클릭해 마이크를 허용한 뒤 다시 허용을 누르세요.",
    none: "마이크를 찾을 수 없습니다. 마이크를 연결한 뒤 다시 허용을 누르세요.",
  },
  zh: {
    store: "带翻译的通话和消息，就在浏览器的侧边栏中。",
    need: "Let Talk 需要使用麦克风才能通话。", open: "只有打开此面板时，来电才会响铃。", allow: "允许",
    title: "允许使用麦克风", explain: "点按“允许”，然后在 Chrome 询问时再次选择“允许”。只需操作一次。",
    done: "设置完成。您可以关闭此标签页并返回 Let Talk。",
    refused: "Chrome 正在阻止麦克风。请点击地址左侧的图标，允许使用麦克风，然后再次点按“允许”。",
    none: "未找到麦克风。请连接麦克风，然后再次点按“允许”。",
  },
};

export const text = (lang: string, key: keyof Texts) => (strings[lang] ?? strings.en)[key];
