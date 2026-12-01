# Архитектура

Слои: `adapters` (контракт, Kinobox, SeasonVar, SNP/декларативный адаптер, реестр) → `core/net` (HostPolicy, SafeDns, OkHttpFetcher) → `catalog` (таксономия, классификатор, дедупликация, CatalogRepository) → `data` (Room) → `sync` (SyncEngine, WorkManager) → `ui` (Compose, ViewModel) + `player` (Media3) + `downloads`.

Сеть: только HTTPS:443 без userinfo; allowlist доменов проверяется на каждом редиректе; SafeDns блокирует loopback/private/link-local/CGNAT/ULA/metadata; лимит частоты на хост, параллелизм, backoff на 429/5xx, лимиты MIME/размера, HTTP-кэш (ETag/Last-Modified). Картинки грузятся Coil через тот же SafeDns и allowlist доменов зарегистрированных адаптеров.

Каталог: единая таблица `content` + привязки `source_content` (каждая запись источника). Одна работа из двух источников — одна карточка, если совпал внешний ID либо оригинальное название+год(+подтверждение); при неоднозначности объединения нет. Объединение обратимо (`unmerge`, флаг `userSplit`).

Состояния UI типизированы (`UiState`): Loading, Content, Empty, Offline, SourceUnavailable, AuthenticationRequired, RateLimited, UnsupportedCapability, AccessRestricted, ParseError, NetworkError.
