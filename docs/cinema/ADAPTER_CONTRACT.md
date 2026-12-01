# Cinema Adapter API 1.0

Интерфейс `CinemaAdapter`: healthCheck, getCapabilities, getCategories, getGenres, browse, search, getDetails, getSeasons, getEpisodes, getLatestEpisodes, getPremieres, getPopular, getPlaybackOptions. Необязательные методы возвращают `AdapterResult.Unsupported` (никаких заглушек с выдуманными данными). Ошибки типизированы (`AdapterError`).

Эпизод различает `airDate` (премьера), `publishedAt` (когда источник опубликовал) и `voiceoverPublishedAt` (когда появилась озвучка); `derived` — серия получена из счётчика, а не из списка.

Воспроизведение: `Direct` (MP4/HLS/DASH, играет Media3; `downloadable` — только если источник разрешает) или `External` (официальная страница). Обход DRM, платных стен, CAPTCHA и авторизации запрещён.

## SNP — Noodle Source Package v1 (импорт без кода)
JSON, схема `noodle.snp/1`, ≤256 КБ, `contractVersion` 1.x. Поля: `id`, `name`, `version`, `homepage`, `domains[]`, `imageDomains[]`, `languages[]`, `kinds[]`, `minIntervalMs`, `list{url,item,link,title,poster,yearRegex,next}`, `search{url(с {q}),…}`, `detail{description}`, `stream{regex,downloadable}` (необязательно: поиск прямой https-ссылки .mp4/.m3u8/.mpd на странице тайтла, только в пределах `domains`; даёт `Direct` для встроенного плеера Media3). Валидация: схема, major версии контракта, формат id, домены (не IP/localhost), все URL — https в пределах `domains`, корректность CSS-селекторов, опциональный SHA-256. Неизвестные поля игнорируются (обратная совместимость с младшими версиями).

## Как добавить третий адаптер
1. Без кода: подготовить SNP-файл и импортировать на экране «Источники → Добавить адаптер».
2. С кодом: наследовать `BaseCinemaAdapter`, объявить `MANIFEST` (домены, возможности), зарегистрировать в `AdapterRegistry.load()`, добавить парсер-тесты на сохранённых фикстурах. Предварительно проверить robots.txt и условия сайта.

## Воспроизведение «официальным плеером» внутри приложения
Если адаптер не отдаёт `Direct`, приложение открывает официальную страницу источника на отдельном экране (`EmbeddedPlayerActivity`, WebView только для видео, навигация ограничена доменами источника по HTTPS). Потоки не извлекаются, защита сайтов не обходится.
