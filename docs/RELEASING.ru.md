# Релизы WG Tunnel X: настройка и обслуживание

**Русский** · [English](RELEASING.md)

## Разовая настройка (≈15 минут)

### 1. Репозиторий

Создайте **обычный** публичный репозиторий `wgtunnelx` (кнопка *New repository*, без README и лицензии). Кнопкой *Fork* пользоваться не стоит: в форках публичных репозиториев расписания GitHub Actions по умолчанию выключены ([документация](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/disable-and-enable-workflows)), а вся автоматика держится на расписании.

```sh
git remote add origin https://github.com/<owner>/wgtunnelx.git
git push -u origin main
```

Если владелец не `bkaganovich-stack`, поменяйте `updateRepository` в `wgtunnelx.properties` — по нему приложение ищет обновления.

### 2. Права Actions

*Settings → Actions → General → Workflow permissions* → **Read and write permissions**. Без этого workflow не сможет пушить слияния, теги и создавать релизы.

### 3. Ключ подписи

Все релизы должны подписываться одним ключом, иначе Android не установит обновление поверх. Храните копию ключа и паролей вне GitHub.

```sh
keytool -genkeypair -v -keystore wgtunnelx.jks -alias wgtunnelx \
  -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 wgtunnelx.jks > wgtunnelx.jks.b64     # macOS: base64 -i wgtunnelx.jks
```

*Settings → Secrets and variables → Actions → New repository secret*:

| Секрет | Значение |
| --- | --- |
| `KEYSTORE` | содержимое `wgtunnelx.jks.b64` |
| `SIGNING_STORE_PASSWORD` | пароль хранилища |
| `SIGNING_KEY_ALIAS` | `wgtunnelx` |
| `SIGNING_KEY_PASSWORD` | пароль ключа |

keytool по умолчанию создаёт хранилище PKCS12: у него пароль ключа совпадает с паролем хранилища, даже если при создании вводился другой. Сборка проверяет секреты до компиляции (`scripts/verify-keystore.sh`) и пишет, какой из них не подходит.

### 4. Токен для слияний `SYNC_TOKEN` (рекомендуется)

**Зачем.** Workflow `x-upstream-release` пушит в `main` коммиты апстрима. Если хотя бы один из них меняет файлы в `.github/workflows` (апстрим правит свои воркфлоу регулярно), GitHub отклонит пуш со встроенным `GITHUB_TOKEN`: для таких коммитов нужно право `workflows`, а выдать его `GITHUB_TOKEN` нельзя. В итоге релиз упадёт на шаге *Push main*, и workflow создаст issue. `SYNC_TOKEN` закрывает эту ситуацию. Пока его нет, workflow пользуется `GITHUB_TOKEN`, и всё работает до первого такого релиза апстрима.

**Создание токена.**

1. Откройте <https://github.com/settings/personal-access-tokens/new> (*аватар → Settings → Developer settings → Personal access tokens → Fine-grained tokens → Generate new token*).
2. **Token name:** `wgtunnelx-sync`. **Description:** например, «слияния апстрима WG Tunnel».
3. **Resource owner:** ваш аккаунт (`bkaganovich-stack`).
4. **Expiration:** максимальный доступный срок. Запишите дату окончания в календарь: после неё слияния снова начнут зависеть от `GITHUB_TOKEN` (см. «Продление» ниже).
5. **Repository access:** *Only select repositories* → `wgtunnelx`. Доступ к другим репозиториям токену не нужен.
6. **Permissions → Repository permissions:**
   - **Contents:** *Read and write*;
   - **Workflows:** *Read and write*;
   - **Metadata:** *Read-only* (GitHub включает его сам).

   Остальные права оставьте *No access*.
7. Нажмите **Generate token** и сразу скопируйте значение (`github_pat_…`): GitHub показывает его один раз.

**Секрет.** В репозитории `wgtunnelx`: *Settings → Secrets and variables → Actions → Repository secrets → New repository secret*. **Name:** `SYNC_TOKEN`, **Secret:** скопированный токен. Если секрет уже есть, нажмите на карандаш рядом с ним и вставьте новое значение.

**Как проверить.** Отдельной проверки нет: токен используется только при слиянии апстрима. Признак, что всё в порядке, — шаг *Push main* в `x-upstream-release` проходит и для релизов, в которых апстрим менял свои воркфлоу.

**Продление.** Когда срок подходит к концу, GitHub присылает письмо. Откройте токен в *Fine-grained tokens* → **Regenerate token**, затем обновите секрет `SYNC_TOKEN` новым значением. Если срок уже истёк, `x-upstream-release` упадёт на первом же шаге (*checkout*) при выходе нового релиза апстрима, и GitHub пришлёт письмо о неудачном запуске. Issue в этом случае не создаётся, потому что до слияния дело не доходит. После обновления секрета запустите `x-upstream-release` вручную (*Actions → x-upstream-release → Run workflow*).

**Безопасность.** Токен действует только на `wgtunnelx` и только с двумя правами. При утечке отзовите его (*Fine-grained tokens → токен → Delete*) и создайте новый.

### 5. Первый релиз

*Actions → x-release → Run workflow*, галочку *bump* снимите: получится `X.Y.Z-x.1` для текущей версии WG Tunnel (у этого репозитория — `5.8.2-x.1`). Дальше всё идёт само.

## Как работает автоматика

1. `x-upstream-release` каждые 15 минут спрашивает `GET /repos/wgtunnel/android/releases/latest`. Черновики и пре-релизы этот эндпоинт не возвращает; дополнительно проверяется, что тег имеет вид `X.Y.Z`.
2. Если релиза форка для этой версии ещё нет, тег вливается в `main` (`scripts/upstream-sync.sh`):
   - удалённые в форке воркфлоу апстрима остаются удалёнными, новые — вычищаются;
   - в файлах с врезками форка берётся версия апстрима, врезки накладываются заново (`scripts/apply-hooks.py`);
   - `xRevision` сбрасывается в 1.
3. Задание релиза ждёт подтверждения, если у окружения `release` заданы обязательные проверяющие (*Settings → Environments → release*): GitHub присылает проверяющему письмо, и задание стартует после *Review deployments → Approve*. Код апстрима собирается рядом с ключом подписи, поэтому перед подтверждением посмотрите на релиз апстрима. Без проверяющих у окружения задание стартует сразу.
4. Тесты → проверка сгенерированных конфигов настоящим Xray-core с базами runetfreedom → подписанная сборка `standaloneRelease`.
5. Только после успешной сборки: push в `main`, коммит с записью релиза в `CHANGELOG.md` (см. «Журнал изменений» ниже), тег `X.Y.Z-x.1`, релиз с APK (`arm64`, `armv7`, universal), `SHA256SUMS`, отпечатком сертификата и заметками апстрима. Релиз помечается как *latest*, и установленные копии предлагают обновиться.

Задержка от релиза апстрима до запроса подтверждения — обычно 15–30 минут: GitHub может сдвигать запуски по расписанию под нагрузкой, а иногда пропускает их часами (WG Tunnel 5.10.0 вышел в 08:06 UTC, и ни один плановый запуск его не подхватил, 5.10.0-x.1 запустили вручную; WG Tunnel 5.10.1 вышел в 07:37 UTC, а первый подхвативший его плановый запуск начался в 13:55; WG Tunnel 5.12.0 вышел в 08:44 UTC, через час его не подхватил ни один плановый запуск, и 5.12.0-x.1 запустили вручную). Если запроса подтверждения нет больше часа, запустите *Actions → x-upstream-release → Run workflow* с пустым полем *upstream_tag*.

## Проверка релиза апстрима локально

Прежде чем одобрить релизную задачу, можно выполнить то же слияние у себя и собрать результат. Скрипт работает на Linux и macOS. Ему нужны `git` с заданными `user.name`/`user.email` (он делает коммиты) и `python3`. Незакоммиченные правки отслеживаемых файлов сначала закоммитьте или отложите: если врезки не встают, скрипт отменяет слияние через `git reset --hard`.

```sh
git switch -c x/sync-X.Y.Z main
scripts/upstream-sync.sh X.Y.Z
echo $?    # 0 — слито; 2 — конфликты, слияние отменено
```

Скрипт добавляет remote `upstream`, если его нет, забирает тег как `upstream/X.Y.Z` и делает два коммита: «Merge upstream WG Tunnel X.Y.Z» и «chore(x): prepare X.Y.Z-x.1» (воркфлоу апстрима удалены, врезки на месте, `xRevision=1`). В коммиты попадают только отслеживаемые файлы, так что неотслеживаемые файлы рабочей копии (логи, скачанные библиотеки) в них не окажутся. При коде 2 ничего не меняется; сливайте вручную, как описано в следующем разделе.

Для сборки нужна версия JDK из `jdk` в `gradle/libs.versions.toml` и Android SDK с платформой, заданной там же в `compileSdk`/`compileSdkMinor`. Путь к SDK укажите в `ANDROID_HOME` или в `sdk.dir` в `local.properties`:

```sh
./gradlew :xray:testDebugUnitTest :app:assembleStandaloneDebug
```

Чтобы выпустить своё слияние, перемотайте на него `main` и запушьте. Релизная задача увидит, что тег апстрима уже слит, и сразу перейдёт к сборке. Следите за двумя вещами:

- Если запуск для более ранней версии апстрима ещё ждёт одобрения, отмените его (*Actions → запуск → Cancel workflow*), чтобы вышла только последняя версия.
- В описание релиза попадают заметки только того релиза апстрима, на котором он собран. Если версия апстрима пропущена, кратко опишите её в `docs/release-notes/X.Y.Z-x.1.md`.

## Если что-то пошло не так

Workflow создаёт issue — его увидит владелец репозитория (уведомление на почту).

**«Upstream X.Y.Z needs a manual merge».** Апстрим изменил код, пересекающийся с форком, вне известных врезок.

```sh
git fetch https://github.com/wgtunnel/android.git tag X.Y.Z
git merge X.Y.Z                 # разрешить конфликты
python3 scripts/apply-hooks.py  # врезки на месте?
./gradlew :xray:testDebugUnitTest :app:assembleStandaloneDebug
git push
```

Затем *Actions → x-upstream-release → Run workflow* (поле тега можно оставить пустым).

**«WG Tunnel X build for upstream X.Y.Z failed».** Слияние прошло, сборка или тесты — нет. Чаще всего апстрим поменял API, которым пользуется код форка (в 5.11.0 апстрим разделил общие настройки: у `TunnelBackendProvider` появился новый параметр, а тема переехала в `DisplaySettings`, из-за чего сломались `XrayModule` и `RoutingViewModel`; это поймала локальная проверка из раздела «Проверка релиза апстрима локально» ещё до подтверждения). Исправьте код в `main`, запустите workflow вручную. Если упала проверка конфигов Xray, смотрите лог шага *Validate generated configs*.

**Расписание перестало запускаться.** *Actions → x-upstream-release → Enable workflow*. Обычно до этого не доходит: workflow сам продлевает себе жизнь раз в сутки.

## Обновление Xray-core

`x-update-xray` раз в неделю проверяет релизы [2dust/AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite). Новая версия коммитится в `main` (`xray/libxray.version` и `xray/libxray.sha256`) только если тесты и `xray run -test` прошли, и попадает в ближайший релиз. Выпустить её сразу — `x-release`.

Теги AndroidLibXrayLite не всегда совпадают с тегами Xray-core: иногда библиотеку пересобирают ради других зависимостей (v26.11.26 и v26.12.2 — это Xray-core v26.11.9 с более новыми зависимостями). `scripts/xray-core-version.sh` берёт коммит Xray-core из `go.mod` AndroidLibXrayLite и находит релиз Xray-core на этом коммите; `scripts/fetch-xray.sh` скачивает этот релиз для проверки конфигов, а если релиза на коммите нет, собирает Xray-core из исходников через Go. В описании релиза и в `CHANGELOG.md` указывается эта версия Xray-core, а не тег AndroidLibXrayLite.

Коммит, который пушит `x-update-xray`, не запускает `x-ci`: GitHub не запускает workflow на пуши, сделанные с `GITHUB_TOKEN`. Это не страшно: `x-update-xray` перед коммитом прогнал те же тесты и проверку конфигов.

**Исправления безопасности в библиотеке.** Посмотрите релиз AndroidLibXrayLite (или diff `go.mod` с прошлой версией) и, если он закрывает уязвимости, выпустите его сразу, не дожидаясь WG Tunnel: закоммитьте `docs/release-notes/<версия>.md` и запустите `x-release` с *bump*. Назовите в заметках версию AndroidLibXrayLite и исправления: если Xray-core не изменился, первая строка релиза и запись в `CHANGELOG.md` выглядят так же, как у предыдущего релиза. Так вышел 5.10.0-x.2: AndroidLibXrayLite v26.12.2 на том же Xray-core v26.11.9, с исправлениями CVE-2026-116591 (zstd) и GO-2026-6278, через день после 5.10.0-x.1.

## Релиз изменений форка

*Actions → x-release* с галочкой *bump*: `5.11.0-x.1` → `5.11.0-x.2`. Код версии растёт как `upstreamVersionCode × 100 + xRevision`, поэтому любые релизы форка обновляют друг друга корректно. В отличие от `x-upstream-release`, он не ждёт подтверждения в окружении `release`: он собирает только то, что уже есть в `main`, поэтому релиз выходит через несколько минут после запуска (у 5.11.0-x.2 — около пяти). Так вышел 5.11.0-x.2, в тот же день, что и 5.11.0-x.1: исправление в `main`, файл с описанием, затем `x-release`.

**Что нового.** Перед запуском `x-release` закоммитьте `docs/release-notes/<версия>.md` (например, `docs/release-notes/5.11.0-x.2.md`) с коротким списком изменений — он попадёт в описание релиза сразу после первой строки. Чтобы поправить описание уже вышедшего релиза, измените файл в `main` и запустите *Actions → x-release-notes* с этой версией: раздел заменится, а не добавится второй раз. Чтобы убрать раздел, удалите файл и снова запустите workflow.

**Журнал изменений.** Каждый релиз сам добавляет запись в [`CHANGELOG.md`](../CHANGELOG.md): перед тегом `scripts/changelog.sh` пишет её (дата, версии WG Tunnel и Xray-core, список из файла заметок) и пушит в `main`, так что тег её уже содержит. Без файла заметок в записи только ссылка на релиз WG Tunnel; чтобы дополнить её позже, закоммитьте файл заметок и запустите *x-release-notes*: он обновит и запись, сохранив её дату. Запись можно поправить и вручную в `CHANGELOG.md`: если у версии нет файла заметок, повторный запуск скрипта её текст сохранит.
