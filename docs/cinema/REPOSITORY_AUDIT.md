# Аудит репозитория

- Репозиторий: mallstorm/NoodleMobile. Оригинальное приложение и ветка `main` (HEAD на старте: `19c3cfd7da465194ce6d7bc5cffb51783d6f0348`) **не изменялись**.
- Рабочая ветка: `feature/category-engine` (точка ответвления `5245e1a`). Только в неё идут коммиты, без force-push.
- Cinema Edition — отдельный Gradle-модуль `:cinema` (applicationId `pro.noodle.catalog`, свой значок, своё хранилище, версия `1.0.0-alpha01`), устанавливается рядом с оригиналом.
- CI: `.github/workflows/cinema-ci.yml` (тесты, lint, debug APK; release по `workflow_dispatch`). Подпись берётся из секретов репозитория, ключей в исходниках нет.
