# NewGPT — roadmap realizacji (stan na 2026-12-05)

## Reguła prowadzenia
Realizacja liniowa: zamykamy etap i jego kryteria akceptacji przed rozpoczęciem następnego. Wszystkie zmiany wyłącznie na `main`. Zakaz tworzenia gałęzi i usuwania istniejących plików. Statusy oznaczają dowody w repozytorium, nie deklaracje.

## Punkt 1 — Powtarzalna, bezpieczna walidacja repozytorium
**Status: w toku.** Repo zawiera lokalny runner CI (Python stdlib), konfigurację pipeline, regresje oraz atomowy raport JSON. Realizacja i dowody punktu 1 są prowadzone lokalnie; GitHub Actions nie jest używany jako warunek ani źródło walidacji. Brak Gradle/Android SDK jest zastępowany kontrolowanymi symulacjami kontraktów infrastruktury, a wyniki rzeczywiste i symulowane są rozdzielane.

- [x] Runner niezależny od GitHub Actions.
- [x] Kontrakt stanów PASS/FAIL/BLOCKED/SKIPPED oraz fail-closed dla statusów nieznanych i pustego pipeline.
- [x] Walidacja konfiguracji: struktura, ID, timeout, typy, ścieżki repo, brak shell-stringów.
- [x] Izolacja subprocess: bez shell, stdin zamknięte, timeout, kontrola błędów narzędzi i kodów wyjścia.
- [x] Redakcja sekretów z environment i pól credential/token/password/secret/API/access/private key; limity logów. Runner simulator `secret-redaction` został rozszerzony o JSON-escaped env-secret, rzeczywiste subprocessy przecinające tail boundary (env secret + Bearer), a fail-closed simulator obejmuje null/list/map status (`4ea3425`, `11d00c9`; redaction testy kopiują wymagane host env (Windows compatibility) `ba61e8c`); scenariusz end-to-end report integruje lexical traversal, NUL, symlink escape/loop (`f8fa8d2`, integracja `0710225`); README opisuje nowe scenariusze (`933af3d`); pełny suite nadal nie został wykonany.
- [x] Raport atomic replace, cleanup po błędzie, test współbieżnych writerów.
- [x] Testy runnera obejmują kontrakt, fail-closed, timeout, nieobecne narzędzie, błędne argv, ścieżki, duplikaty, redakcję i raport.
- [x] Pipeline `tools/internal-ci/runner.py` jest skonfigurowany do uruchamiania testów kontraktowych runnera oraz symulacji środowiskowych; hosted Actions nie jest wymagany. Konfiguracja pipeline nie stanowi dowodu, że pełny zestaw został wykonany w bieżącym środowisku.
- [x] Gradle JVM/domain tests oraz debug build zapisane jako działania pipeline; deploy urządzenia wymaga jawnego opt-in. Dodatkowa bramka `deploy_debug.py` nie ufa PASS adaptera symulacyjnego: wymaga realnego Gradle + SDK, świeżego APK wytworzonego przez bieżące `assembleDebug` i dopiero potem wykonuje `adb install`; testy regresji blokują brak toolchainu i instalację starego artefaktu (`083ccde`, `d01edc8`, `58f482f`, `92162f6`, `941414f`, `93e8828`, `da94f7c`, `b7a2bab`, `b4c85d7`, `c3de6e9`, `2a14009`, `a904ec1`, `2db6848`, `b9c29bb`, `cf11c3c`, `e7bbf73`, `03b9831`, `5b78d9a`, `80acafc`, `0b6e266`, `a277766`); statyczny scan pliku testowego wykazał 57 metod testowych i brak duplikatów nazw; testy obejmują brak toolchainu, nieaktualny/corrupt/oversized/symlink APK, duplikat manifestu, nieudany build oraz poprawną ścieżkę realnego build→install; APK przed instalacją przechodzi bounded ZIP + `AndroidManifest.xml`; README techniczne i instrukcja CI opisują tę samą bramkę (runner bounded output + redaction: `b195594`, build+adb use same subprocess boundary docs `e692535`); limit działania obejmuje pełny budżet realnego builda i instalacji.
- [ ] Wykonanie pełnego `tools/internal-ci/tests/test_runner.py` i zapis wyniku test-runnera. Brak checkoutu w aktualnym środowisku roboczym nie jest traktowany jako awaria testu ani PASS.
- [x] Dodano deterministyczny simulator infrastruktury `tools/internal-ci/simulate_environment.py`, test integracyjny `test_environment_fault_simulator_reports_pass` uruchamiający go z zestawu runnera oraz wymagany krok `runner-environment-simulations` w `tools/internal-ci/actions.json`: rzeczywisty moduł runnera, symulowany brak executable, timeout subprocess, redakcja sekretów z zachowaniem parsowalnego JSON, fail-closed, zgodność kodu wyjścia `main()` z raportem, osiem równoległych writerów atomowego raportu fake-Gradle adapter sprawdzający dokładne argv dla `testDebugUnitTest` i `assembleDebug` przy braku SDK/Gradle oraz 32-pomiarowy benchmark raportu zapisujący p50/p95/p99 i szczyt alokacji Pythona. Raport symulacji jawnie ustawia `actual_android_compile_performed: false` — to nie jest PASS kompilacji Androida ani testów JVM. Dla zadań Android pipeline uruchamia `android_validation.py`: przy kompletnym toolchain wykonuje Gradle, a przy braku narzędzi sprawdza deterministyczny adapter argv i jawnie raportuje `actual_execution_status: BLOCKED`, `actual_android_compile_performed: false`, `apk_generated: false`; PASS dotyczy symulacji kontraktu, nie kompilacji/testów Androida. Adapter SDK odczytuje niezależnie `ANDROID_HOME` i `ANDROID_SDK_ROOT`, wybiera istniejący katalog oraz przekazuje wybraną ścieżkę do realnego Gradle i deploy; regresje `834c06d`, `49c6dba`, `bbbd525`, `6d70f53`. Isolated Python harness potwierdził fallback do `ANDROID_SDK_ROOT` i eksport obu env do Gradle (PASS; nie build aplikacji). Symulator nie wymaga GitHub Actions, Gradle, Android SDK, sieci ani urządzenia.
- [ ] Rzeczywiste Gradle JVM tests/debug build: **BLOCKED** w środowisku bez checkoutu, executable Gradle i Android SDK. Zastępstwo inżynieryjne jest uruchamiane przez adapter i oznacza wyłącznie PASS kontraktu narzędzia; nie deklaruje kompilacji, testów Kotlin ani APK.
- [ ] Potwierdzić integralność report/summary i uzyskać wynik PASS dla całego etapu.

**Ostatnie zmiany:** fail-closed summary przy niehashowalnych statusach: `2125c7a`, `5e516cc`; fsync katalogu raportów po atomowym rename dla trwałości po awarii: `12823db`, test regresji `0833a63`; APK walidator fail-closed dla nieobsługiwanej kompresji i uszkodzonych strumieni: `947d56d`, `d095954`, `5069594`, `db14949`, `64bf00b`, `0fb2693`, `42f51a0`; dokumentacja trwałości raportu: `e28b360`; testy credential/timeout: `bff8161`; redakcja krótkich env secrets: `72db8d3`; test access credentials: `0d32883`; inline access-key: `58b30ae`; obsługa wartości JSON/Bearer i poprawne escapowanie regexów: `c5c79d7`; korekta składni quoting regexów: `8d4e292`; regresja JSON/Bearer: `b8d2a36`; zachowanie poprawnej struktury JSON w redagowanych logach i asercje parsowania: `af38dca`, `c34d0be`; test niezerowego exit code przy awarii zapisu raportu: `7b3dd9c`; preflight kompilacji runnera bez zapisu bytecode: `524058b`, kolejność pipeline potwierdzona testem: `33b9e12`; walidacja ścieżki raportu przed side-effectami i test regresji: `bde497d`, `44b9d72`; odporność resolve na symlink-loop i escape przez symlink dla cwd/config/report, strict resolution istniejących ścieżek i NUL guard report-dir: `653faa4`, `aa902a1`, `b82e9bd`, `6e94f19`, `1a31b00`, `31bdec5`, `eb1e574`; action metadata name jest limitowane, odrzuca control chars i redaguje env-secret przed stdout/report (`2de6577`, `0599642`, fixture fix `d7df83f`); limity config JSON 1 MiB, 64 akcji, argv item/count/łączny rozmiar i cwd oraz testy boundary (`e095196`, `8a64417`, `da685c7`); UTF-8 strict rejection unpaired surrogate in name/argv/cwd (`2b292b5`, `2c4bd4c`); README uzupełnione o kontrakt (`ce5e44b`); redaction zachowuje stały bounded overlap 64 KiB dla env/credential patternów przy cięciu tail logu (poprawiono trimming do `capture_limit`, nie widocznego tail: `b77410e`) i suppressuje output przy env-secret >64 KiB; regresje `030789e`, `a8441bc`, `78223d3`, `1a7f025`; regex unlabelled Bearer obejmuje `_` w base64url i testy używają tokenu z underscore (`f782fdc`, `e6f007e`, `3194d2a`); isolated regex harness PASS dla tokenu base64url z `_` (nie pełne runner suite). redakcja obejmuje również raw + JSON-escaped env-secret (quotes, backslashes, controls, Unicode), test `1fbac67`, `e275d8c`; multiline PEM private-key bez credential label jest redagowany (`1051bd3`, `9c702c5`, newline fixture `5412fbf`); Authorization: Basic redaguje cały multi-token header, Cookie/session names added (`dd59ebb`, regex fix `786dae4`, tests `26c04b4`); isolated regex harness PASS dla Basic + session cookie, bez pełnego suite. isolated regex harness PASS dla RSA PEM delimiters (nie pełne suite). oversized raw env-secret odrzucany przed alokacją escaped representation (`c9950b6`); wariant JSON używa surrogate-safe ASCII escaping (`df80c7a`); test lone-surrogate env value `926b787`; izolowany Python JSON harness potwierdził parsowalny output po redakcji (PASS; nie pełne testy). izolowany Python harness potwierdził redakcję JSON-escaped newline/quote/Unicode i zachowanie parsowalnego JSON (PASS; nie pełne testy runnera). instrukcja internal CI zaktualizowana (`8b27205`, summary PASS acceptance clarified `1a9fcb4`, runner README `0ba878d`, expanded redaction classes `a7b6c02`); wymagania SDK i dwie zmienne lokalizacyjne udokumentowane (`d8a3f61`); README podaje dokładne NDK 29.0.13113456 i CMake 3.31.6 prerequisites (`742229c`); engineering CI odnotowuje wszystkie pakiety i offline cache (`a336d05`); izolowany harness helpera sprawdził poprawną ścieżkę brakującego katalogu, symlink escape, loop i `..` (PASS; nie pełne testy runnera). instrukcja uruchamiania i wymagania środowiska: `b05ca33`. Zmiany zapisano na `main` i potwierdzono odczytem; lokalnie uruchomiono samodzielny Python fixture test nieobsługiwanej kompresji ZIP i potwierdzono, że parser odrzuca ją (`NotImplementedError`); to test fixture/standardowej biblioteki, nie pełne repo suite. Wykonanie pełnego suite pozostaje niepotwierdzone.


**Bezpieczeństwo logów (kolejna regresja):** po inspekcji wzorca wykryto przypadek, w którym redakcja credentiali mogła uszkodzić końcowy delimiter JSON lub ponownie przetworzyć token Bearer. Zmieniono redakcję na pojedynczy wzorzec z zachowaniem cudzysłowów i schematu Bearer; rozszerzono nazwy pól o prefiksy (`client_secret`, `refresh_token`, `id_token`). Przykładowe przypadki odtworzono lokalnie i potwierdzono poprawne parsowanie JSON oraz usunięcie wartości. Pełny test repo nadal wymaga uruchomienia w środowisku repozytorium.

**Regresja pokrycia:** dodano test jednostkowy dla `client_secret`, `refresh_token` i `id_token`, sprawdzający zarówno brak oryginalnych wartości, jak i parsowalność struktury JSON po redakcji (`53a2f3d`).

**Dodatkowa granica redakcji:** uwzględniono sekrety w cytowanych wartościach zawierających spacje (w tym Bearer), zachowując cudzysłowy i poprawny JSON. Dodano regresję dla obu przypadków (`ec9d492`); wzorzec zweryfikowano lokalnie na przykładowych payloadach.

**Redakcja bearer bez etykiety:** logi zawierające samodzielny prefiks `Bearer` (bez `Authorization:`/nazwy pola) są teraz redagowane; dodano regresję dla tokenu base64url. Zmiany: `1465d01`, `b55dfb5`. Test pozostaje nieuruchomiony na pełnym checkoutcie i nie jest raportowany jako PASS.

**Fail-closed dla pominiętych wymaganych akcji:** summary nie traktuje `SKIPPED` jako sukcesu, chyba że akcja została pominięta wyłącznie z powodu jawnego opt-in (`OPT_IN_REQUIRED`). Dodano regresję dla pominięcia wynikającego z błędu upstream (`56dcfc4`, `4c5720e`).

**Brak pozytywnej walidacji:** summary wymaga co najmniej jednej rzeczywiście wykonanej akcji `PASS`; pipeline składający się wyłącznie z opt-in `SKIPPED` nie może zakończyć się sukcesem. Regresja testowa (`0e406b1`, `546fc64`).

**Lokalna walidacja summary runnera:** wykonano odizolowane asercje na aktualnym kontrakcie summary: pusty pipeline, opt-in-only, PASS + legal opt-in skip, wymagany skip i nieznany status — PASS. Pełne `tools/internal-ci/tests/test_runner.py` nadal nie zostało uruchomione z checkoutu repo.

**Timeout procesu potomnego (regresja):** runner używa teraz odrębnej grupy procesów na POSIX i przy timeout zabija całą grupę, nie tylko bezpośredni proces; zapobiega to pozostawieniu potomków utrzymujących otwarty pipe stdout/stderr i blokujących zakończenie runnera. Dodano test uruchamiający potomka dziedziczącego pipe. Zmiany: `62b197e`, test: `925637f`, stabilizacja cold-start: `2c5aa97`, wydłużenie marginesu testu pod wolne CI: `76f4d9f`. Izolowany harness procesu potomnego PASS (2 s timeout, potomny proces dziedziczący pipe został przerwany); test repo nie został uruchomiony na checkoutcie, więc punkt pozostaje IN_PROGRESS, bez deklaracji pełnego PASS.


**Aktualizacja regresji pipeline:** test konfiguracji wymaga teraz kolejności `runner-source-syntax` → `runner-contract-tests` → `runner-environment-simulations` → walidacje Androida, dzięki czemu nie można przypadkowo usunąć bramki symulacji (`18291e2`). Test symulatora sprawdza również dokładny, unikalny zestaw ośmiu scenariuszy, a sam moduł odrzuca brakujące, powielone lub nieoczekiwane przypadki (`549c228`, `8819015a`); nadal jest to wzmocnienie kontraktu, nie wynik wykonania pełnego suite. Poprawiono również wzorzec wykrywania plików tymczasowych w symulatorze atomowych raportów, aby odpowiadał rzeczywistemu sufiksowi `.json.tmp` używanemu przez runner (`2bf5616`). Adapter Gradle w symulacji używa teraz `sys.executable -c` zamiast shebang/chmod, więc scenariusz działa także na Windows (`e4d60fe`, `10e245a`). To korekty kodu/testów, nie wynik wykonania pełnego zestawu; lokalny isolated harness potwierdził zachowanie argv `sys.executable -c` dla `assembleDebug` (PASS; nie uruchomiono pełnego adaptera/suite); status punktu 1 pozostaje w toku.

**Kryterium zamknięcia:** pełne testy runnera lub deterministyczny test-simulator rzeczywistego modułu runnera PASS, testy JVM/build zakończone albo precyzyjnie sklasyfikowane BLOCKED (nie PASS), raport bez wycieku sekretów i z kodem procesu zgodnym z podsumowaniem. Simulator jest niezależnym dowodem kontraktów runnera, a nie substytutem kompilacji Androida.

## Punkt 2 — Audyt bazowy aplikacji i kontraktów domenowych

**System prompt UTF-8 validation:** ChatRequestValidator rejects malformed surrogate sequences and enforces a 128 KiB UTF-8 system prompt budget alongside the 32k-char cap; added regression (`bcbc10e`, `79dd987`).

**Unicode-safe prompt truncation:** UTF-8 helper now clips by codepoint/byte budget without splitting surrogate pairs; AgentRuntime validates original prompt before memory writes and limits augmented cognitive context to ChatRequestValidator's byte ceiling (`1b4b829`, `7e376e4`, `4b80083`, `36ba8f7`, `2c9b909`). Isolated `kotlinc` harness executed against copied production helper logic: PASS 8 UTF-8/codepoint boundary and overflow assertions (not full Gradle/JUnit run).

**Agent chat retry idempotency:** agent messages now derive stable role-specific IDs from conversation+operation key, persist only a SHA-256 base-request fingerprint in Room (migration 4→5), return a completed assistant row on exact logical retry, reject changed base prompt/system/provider config, and retry fixed failure/cancel markers rather than treating them as success. Current enriched retrieval prompt may vary without invalidating the stable operation fingerprint. Pure contract tests cover key scope, fingerprint changes and cache eligibility (`f69a128`, `e6b3fd5`, `f00dd11`, `9da0f8a`, `a1043a1`, `d2c4ea4`, `842fa0a`, `5139bb6`, `ff7ab3f`, `e5aba05`, `9c7bc6a`); AGENTS.md documents the durable request identity and retry boundary (`4087ee2`). Room test verifies request fingerprint persistence, stable row lookup/replacement and deletion.

**Chat ordering/clear race:** AI row previously used `userTimestamp+1ms`, which could reorder an immediate next send; both rows now share monotonic timestamp from latest persisted row and use rowid tie-break in DAO observe/recent. `clearHistory` shares per-conversation mutex so an in-flight generation cannot resurrect cleared history (`f11ab50`, `bf0ddbd`); DAO regression checks stable live and recent ordering at equal timestamps (`8103570`, `ddc88ca`); assertion treats timestamp equality as valid while checking rowid order.

**Outbound web SSRF:** URL guard odrzuca userinfo, niestandardowe porty, loopback/private/link-local/reserved IPv4, ULA/link-local/documentation IPv6 oraz DNS hostname wskazujący choć jeden non-public address; URL/hostname są limitowane. HTTP redirects wyłączone, web body stream jest limitowany do 512 KiB i non-2xx odrzucane (`97393e0`, `f0e1fce`, `0c0c70d`, `ffd9ddb`, `ab7517f`, `30cda9f`, `f6a2045`, `4cf2d72`, `6b60667`, `1d89322`, `1e93d0f`, `f03aee3`, `c98fc84`, `6a079ae`, `d320dc3`, `d37eb92`, `e110feb`, `f9f0b2f`, `1e93d0f`, `948c867`, `6eb56d7`); redirect following is disabled in Ktor and OkHttp engine layer (not just plugin-level). DNS resolution is now a domain port with production JVM adapter and deterministic offline private/mixed-address tests; HTTP request/connect/socket timeouts: 20s/10s/15s. Isolated `kotlinc 1.9.0` IP classification harness PASS (17 private/reserved + 2 public cases); independent URL policy harness PASS (15 blocked, 2 public literals, 2 private/mixed DNS fixtures). DNS rebinding defense is enforced at the transport boundary: URL admission checks literal IPs and hostname syntax without blocking DNS, while OkHttp's actual socket-time resolver applies shared public-IP policy to every hostname answer; mixed/private answers fail closed. Offline resolver tests cover public, private, mixed, empty and thrown DNS outcomes (`3546f2f`, `416b6d1`, `e6950e1`, `af387ff`, `40f6470`, `cb4e847`, `095c0a0`, `ad2737a`, `d61b051`, `fc56c6d`, `151fc08`, `ae6eff7`, `e9646cc`, `c280e92`, `938361c`, `fe38e4c`, `043196d`, `1131df5`); Hostname admission is now nonblocking; DNS policy is applied only at actual OkHttp socket resolution, avoiding a redundant blocking preflight lookup; URL regression now explicitly rejects reserved IPv4, future IPv6 documentation and IPv4-mapped private literals. Isolated `kotlinc` harness PASS: socket DNS public-only, private/mixed/empty/failure and IETF reserved address checks; OkHttp API wiring still awaits full Gradle compilation.

**IANA IPv4 protocol-assignment exceptions:** poprawiono klasyfikację `192.0.0.0/24`: cały blok jest blokowany dla outbound SSRF poza `.9` i `.10`, które IANA oznacza jako globally reachable; regresje URL obejmują `.8`, `.170`, `.171` oraz oba dozwolone anycasty. Commit produkcyjny `75922b3`, test `b8b148e`. Izolowany harness `kotlinc 1.9.0` uruchomiony na kopii bieżącej klasy: PASS po audycie wyjątków IANA (25 blokowanych zakresów/literalów, 17 dozwolonych publicznych/allocated w tym IPv4 `.9`/`.10`, AMT/AS112/ORCHIDv2/Drone Remote ID, globalne 2001:200/2001:300 i 2001:1000; mapowanie IPv4 private nadal blokowane). Harness kopii aktualnej klasy `kotlinc 1.9.0` PASS; source/test commits: `5c68f25`, `e843248`, `adcb8f5`, `938f632`, `81aefed`, `3aafa17`. Testy JUnit/Gradle nie zostały uruchomione w tej sesji.

**IPv6 ORCHID reserved-prefix SSRF regression:** audit IANA IPv6 registry wykazał, że `2001:10::/28` (deprecated ORCHID) pozostaje poza globalnie routowalnym zakresem; poprzednia klasyfikacja dopuściłaby tę klasę adresów. Dodano jawny blok i URL regression (`5c68f25`, `e843248`). Walidacja JUnit/Gradle pozostaje pending.

**IPv6 IANA more-specific allocation correction:** poprzedni test blokował `2001:3::/32` (AMT) mimo `Globally Reachable=TRUE` oraz kod błędnie traktował bajt `bytes[2]` jako pełny hextet, blokując globalne zakresy `2001:200::/23` i `2001:300::/21`. Klasyfikacja działa teraz na pełnym drugim hextetcie i whitelisting dokładnych wyjątków IANA (PCP/TURN/DNS-SD, AMT, AS112-v6, ORCHIDv2, Drone Remote ID); dodano pozytywne/negatywne URL testy (`adcb8f5`, `938f632`). Potwierdzenie standardu: IANA IPv6 Special-Purpose Registry, aktualizacja 2025-10-09. Gradle/JUnit nadal pending.

**IPv6 ORCHID prefix-mask boundary:** kontrola `/28` została skorygowana do prawidłowych bitów drugiego hextetu (`2001:0010`–`2001:001f`), a nie bajtu trzeciego, co wcześniej mogło odrzucać przydzielony globalnie `2001:1000::/20`. Dodano allow-regression `2001:1000::1` obok reject `2001:10::1` (`81aefed`, `3aafa17`). Harness jest aktualizowany przed kolejnym wynikiem; JUnit/Gradle pending.

**Socket-time DNS regression coverage:** `PublicOnlyOkHttpDnsTest` now also checks IANA globally reachable IPv4/IPv6 exceptions are accepted and reserved IPv4/ORCHID addresses are rejected at the actual resolver boundary (`b2c7d79`). Source committed; Gradle/JUnit not run here.

**Retrieval query CPU bounds:** MemoryGraphStore i LocalRagStore ograniczają parsing query do 16 KiB; memory scoring max24 terms, RAG max8 terms/64 chars. Eliminuje adversarial prompt z tysiącami regex scans i dużymi token lists (`d434102`, `fc66cd5`, `e66b4ec`, `94e13f5`, `3beb17e`); query and term caps also clip by Unicode code point.; retrieval scoring now searches original text with case-insensitive offsets, preventing Unicode lowercase expansion from shifting snippet windows.; regression test for oversized adversarial distinct-term memory queries (`7cedc28`).

**Local RAG safety/performance:** `LocalRagStore` teraz ma serializowany Mutex dla import/clear/read, import stream z limitem 256 KiB chars, limit 100 docs/16 MiB state, AtomicFile rollback, zachowanie i jawny błąd na uszkodzonym JSON, ograniczony query term/occurrence i snippet 6k; testy concurrent import, clip, corruption preservation i backup cleanup (`2a0b4b4`, `b9735d7`, `7ca1c66`, `7916c22`, `7329883`, `2d77b33`, `0ebc81f`, `7b2778d`, `746962e`, `LocalRagStoreTest`); same-URI import hashes normalized URI with SHA-256 and replaces existing row idempotently; concurrency tests verify unique imports don't lose updates and same-source retry doesn't duplicate; persisted source fingerprint format is validated on read (`c38221e`, `711c93e`, `a5155d9`, `0c16e63`). legacy RAG payload load normalizes newest 100 docs and Unicode-safe name/text limits; retrieval skanuje newest 32 dokumentów i lazy materializuje scoring, aby koszt lookup nie zależał od całego 100-document corpus. Document names/text and extracted snippets now clip on Unicode codepoint boundaries (no unpaired surrogate after read/window truncation; commits `7ca1c66`, `7916c22`, `7329883`). Document names/text and extracted snippets now clip on Unicode codepoint boundaries (no unpaired surrogate after read/window truncation) (`7ca1c66`, `7916c22`, `7329883`, `a5155d9`); isolated Kotlin snippet-boundary harness PASS.

**Grounding context budget:** RAG documents, retrieved memory and web response są przycinane per-source i łącznie do 24k znaków przed złożeniem system promptu (≤32k); pętle kończą materializację po wyczerpaniu budget. TopK prefs już mają clamp1..12 (`815faed`, `37ee617`).

**History refill semantics:** oversized recent rows są pomijane, a selector skanuje dalszą część pobranego bounded batch, aż zbierze 40 kwalifikujących się messages lub wyczerpie batch; regression test 40 oversized + 40 valid (`f81a5ca`, `5054691`); local `kotlinc 1.9.0` harness PASS dla chronology, stale rows, per-message UTF-8 cap i refill.

**Supervisor metadata cap:** rejection reasons are clipped to `AgentNodeResult.MAX_ERROR_CHARS` before construction, so malicious/large verification output cannot trigger a second constructor failure/retry (`3c1c172`).

**Historia timestamp collision:** recent SQL sort doprecyzowano o `rowid DESC`, aby dwie wiadomości o tym samym millisecond timestamp nie były zwracane w losowej kolejności; test wstawia kolidujące timestampy i sprawdza insertion order (`b6f9979`, `9f66f1a`).

**History hygiene:** selector pomija stale `isPending` rows i puste assistant messages, które po crashu mogły trafić do kolejnego provider request (`e10686f`, `7e1928c`); regression test for pending and empty assistant rows (`f978cb1`).

**Provider history window:** `sendInternal` wcześniej pobierał cały transcript przez `observe().first()`, bez token/memory cap. Dodano Room `recent(conversationId,80)` (bounded refill) → 40 context rows z indeksem `(conversationId,timestamp)`, migration 3→4 i selector chronologiczny z limitem 128 KiB UTF-8/32 KiB per message; pełna historia nadal zostaje w DB/UI, tylko inference context jest bounded. Room test sprawdza newest 40 i conversation isolation (`c1c2317`, `f7df94d`, `55144be`, `27643db`, `d2402ca`, `1e30d5a`, `2812206`, `54fa185`, `4cbf0c2`); lokalny `kotlinc 1.9.0` harness dla bounded history/chronology/pending rows/UTF-8 cap: PASS (izolowany).

**Streaming output budget:** provider token stream jest ograniczony do 256 KiB UTF-8 bez alokowania pełnego byte-array na każdy token; pending assistant row aktualizowany co ≥4 KiB zamiast per token, final commit zachowany. Chroni przed nieograniczonym response i O(n²) write amplification (`54a518f`, `dd81aae`, `aa17285`).

**Chat pending-row lifecycle:** pamięć robocza/RAG mogły rzucić wyjątek po utworzeniu pending assistant row, pozostawiając UI w „Generowanie…”; try/catch obejmuje teraz grounding + inference i zawsze finalizuje row bezpiecznym markerem. `web` optional path nie połyka coroutine cancellation; zapis pamięci trwałej po zatwierdzonej odpowiedzi jest izolowany i nie nadpisuje success (`8f47e9a`).

**UTF-8 budget primitive:** dodano allocation-free code-point byte counter, early-stop na limicie i fail-closed dla malformed surrogate, z testami ASCII/BMP/CJK/emoji/overflow (`9fced6e`, `cabecce7`, `7998bf7`, `f9157ad`, `dd22e41`). Helper zastosowano także do chat request, workload request/result i wszystkich wejść/wyjść DAG, dependency aggregate; usunięto `toByteArray()` z walidacji nieufnych, potencjalnie ogromnych stringów (`e8dc931`, `8d0ab18`, `d8cc602`, `8e21cd9`). Lokalny harness `kotlinc 1.9.0` PASS dla codepoint sizes, early cap i malformed surrogate.

**Chat request validator — lokalny harness:** skompilowano logikę kontraktu w `kotlinc 1.9.0`; PASS dla dokładnej granicy 128 KiB UTF-8, wielobajtowego overflow, prefiksowanego ID agenta, blank prompt i oversized system prompt. To izolowana walidacja, nie JUnit/Gradle.

**Receipt invariant:** `AgentNodeResult` odrzuca retryable cancellation i error metadata >2048 znaków; scheduler normalizuje CANCELLED do `retryable=false` i nie przechowuje error/response od executor (`32aec1e`, `de4bca9`, `c4707db`).

**Boundary alignment:** limit conversationId podniesiono do 160 znaków, aby legalny `agent:` + maksymalny ID agenta (128) nie był odrzucany przez walidator (`f8b8884`); test prefixed max-length ID (`e058029`).

**Agent Builder persistence state:** save/delete/reset wcześniej kończyły coroutine exception bez przekazania błędu do ekranu. Operacje rozróżniają CancellationException od persistence failure i pokazują bezpieczny komunikat w istniejącym validationErrors panelu (`a9b03f1`).

**Chat input contract:** walidacja przed odczytem historii/DB/provider: niepusty prompt, UTF-8 ≤128 KiB, conversationId ≤128 znaków i system prompt ≤32k; multibyte payload liczy bajty, nie UTF-16 code units. UI rozróżnia invalid input od inference error; testy graniczne ASCII/Unicode/system prompt (`8302816`, `bcd3b11`, `5d06347`, `7e39b4a`).

**Chat współbieżność:** send/sendAgentMessage dla jednego conversationId są serializowane przez 32 bounded lock stripes; zapobiega to równoległym snapshotom historii i przeplataniu tokenów w jednym assistant row, bez nieograniczonej mapy Mutex (`027e73b`).

**Chat inference failure contract:** provider exceptions nie są już zwracane jako zwykły tekst, który Agent Supervisor mógł uznać za sukces. Repo zapisuje stały, bezpieczny marker i rzuca `ChatInferenceException`; ChatViewModel zachowuje CancellationException, ustawia Error, a ekran pokazuje komunikat. Naprawiono również maskowanie błędu obserwacji historii jako pustego stanu i obsłużono failure clearHistory (`c271fb5`, `54c2f06`, `3eda386`, `f71477d`, `06be610`); test kontraktu fixed safe exception (`9e9a379`).

**Testy prezentacji:** wydzielono deterministyczne mapowanie `ExecutionReport` na `SUCCESS/ERROR/EMPTY` i dodano unit tests dla pełnego raportu, częściowej awarii z BLOCKED oraz pustego pipeline (`8f289f2`, `6e5f4e8`); lokalny harness `kotlinc 1.9.0` potwierdził mapping success/partial failure/empty: PASS (izolowane).

**Terminal receipts:** SUCCEEDED usuwa niepotrzebny error field, CANCELLED nie zachowuje output ani błędu dostarczonego przez adapter; regresja sprawdza sekret w cancelled receipt (`77d02a0`, `d1a7e7d`).

**Prompt budget runtime:** agregat rezultatów zależności i finalny prompt przekazywany do ChatRepository są limitowane do 32k/64k znaków, niezależnie od limitów DAG na UTF-8 bytes, aby nie rozbudowywać niekontrolowanie kontekstu wieloagentowego (`f9b2d9d`).

**Retry semantyka:** `AgentNodeResult` rozróżnia błędy retryable/permanent. Scheduler respektuje `retryable=false`, nie ponawia deterministycznego odrzucenia Supervisor i nie kopiuje treści błędu executora do raportu. Dodano regresję sprawdzającą pojedyncze wywołanie i brak wycieku (`27ee51d`, `ab0347e`, `44b0a20`, `d4b5e87`).

**Runtime report + UI states:** `runPipeline` zwraca pełny `ExecutionReport` zamiast odrzucać wszystkie węzły FAILED/BLOCKED z listy wynikowej. `AgentsViewModel` udostępnia `IDLE/LOADING/SUCCESS/EMPTY/ERROR/CANCELLED`, bezpieczne komunikaty i report; ekran pokazuje progress, anulowanie i status per agent (`15142f9`, `95adaf1`, `abe0fbc`, `ace5c48`). Dodano testy sanitizacji błędów executora (`0958a0c`, `bb7c3ff`).

**Korekta semantyki handoff:** wcześniej `A.handoffs = [B]` tworzyło w DAG zależność `A` od `B`, czyli uruchamiało źródło dopiero po celu i odwracało przepływ Coordinator → specialist. Dodano `AgentPipelinePlanner`, który interpretuje deklarację jako krawędź `A → B` i buduje `B.dependsOn = [A]`, z iteracyjną ekspansją, limitem 1024 i kontrolą agentów wyłączonych. Testy obejmują kierunek, 40-węzłowy łańcuch i disabled target (`ff48bdaf`, `76f10d9`, `948361f`).

**Walidacja izolowana planner:** skompilowano lokalnie `kotlinc 1.9.0` kopię algorytmu wraz z modelami kontraktowymi i wykonano asercje kierunku `A → B`, 40-node expansion i odrzucenia disabled target: PASS. To nie zastępuje testów JUnit/Gradle na repo.

**Agent DAG — izolacja kontekstu i budżety:** executor otrzymuje teraz wyłącznie wyniki jawnych zależności (zamiast wszystkich wcześniejszych, w tym niezależnych węzłów). Dodano limity UTF-8 wejścia per-node/plan, output per-node/plan i sumaryczny payload zależności; błędy executorów nie zapisują surowych message/exception (mogły zawierać prompt/sekrety). Regresje sprawdzają brak przecieku wyników niezależnego node, output ponad limit i wejście wielobajtowe (`27bcdce`, `7d9f512`, `e837e2e`).

**Audyt kontraktu agent DAG (praca rozpoczęta w punkcie 2):** zastąpiono rekurencyjne wykrywanie cykli algorytmem Kahn O(V+E), dodano jawne limity registry/ID/handoff/tools/skills oraz kontrolę duplikatów/self-handoff. Regresje obejmują 3000-węzłowy cykl bez rekurencji i registry ponad limit (`739dfd1`, `1d21d93`).

**Rozszerzenie walidacji danych trwałych:** `validateGraph` sprawdza również długości nazw, opisów, system promptów oraz deklaracji tools/skills przed budową grafu. Dodano regresję dla promptu ponad 32 KiB (`7fab486`, `86451cf`). Kopię aktualnego algorytmu wraz z kontraktem modelu skompilowano lokalnie `kotlinc 1.9.0` i uruchomiono harness: PASS dla 3000-węzłowego cyklu, 3000-węzłowego DAG, duplikatu krawędzi, limitu registry i promptu ponad limit. To walidacja izolowana, nie wynik Gradle ani pełnego repo; nie oznaczono etapu jako PASS.
- Zmapować moduły, publiczne API, zależności i aktualne testy.
- Ustalić stan kompilacji, testów i błędów bazowych.
- Uzupełnić brakujące testy krytycznych kontraktów; bez refaktoryzacji poza zakresem punktu.

## Punkt 3 — Runtime/agent orchestration

**Agent pipeline retry identity:** `runPipeline` now accepts caller-owned bounded `operationId`, propagates it to `AgentExecutionPlan.id` and node checkpoint/memory/chat operation keys; omitted ID retains UUID one-shot behavior. Planner validates stable ID grammar and tests exact identity/invalid input (`fc0a296`, `b09184f`, `ea53bc5`, `fd66fa0`, `bba187a`, `bb857da`, `7f5db2d`, `4c378bb`); node keys are SHA-256 bounded to 64 chars, keeping downstream memory idempotency suffixes within 256-char contract. Isolated `kotlinc` planner harness PASS for explicit plan ID and deterministic distinct 64-char node keys (stubbed graph validator; full suite remains pending). Direct `AgentRuntime.run` now validates optional operation IDs before cognition/memory writes (`e6ce901`).

**Agent input byte compatibility:** DAG node cap aligned to chat contract at 128 KiB UTF-8; AgentRuntime truncates constructed instruction to 32k chars (≤128KiB worst-case UTF-8) rather than producing a character-count-valid but byte-invalid prompt. Multibyte regression updated (`d0b5c73`, `2c4dbcf`, `f69d3b0`).

**Scheduler duration clock:** elapsed report duration now uses `System.nanoTime()` rather than wall clock, preventing negative/incorrect latency when device clock changes (`f61b5e9`). **Deadlines:** each node attempt has bounded 1..300s timeout (default120s), pipeline deadline bounded1..900s (default10m); timeout maps to safe FAILED/CANCELLED report entries and propagates child cancellation. Regressions cover node and pipeline deadline (`3beabaf`, `5228111`).

**Checkpoint retention:** `CheckpointStore` był nieograniczoną mapą i zachowywał jeden wpis na każdy pipeline run bez TTL/clear. Dodano synchronized bounded store (256 run checkpoints), deterministyczną evikcję najdawniej zapisanego (LRU save-order) i test granicy/clear (`1a9dd6e`, `4604711`); lokalny harness `kotlinc 1.9.0` potwierdził cap 256 i eviction indeksów 0..43 z 300 entries: PASS (izolowane, nie Gradle). To nadal checkpoint in-memory, nie durable resume. **Payload hardening:** payload ≤32 KiB UTF-8, ID/stage bounds, malformed UTF-16 fail-closed; resave odświeża LRU insertion order zamiast ufać caller timestamp; regresje invalid/oversize/recency (`763cfe7`, `9e29061`, `b5a7919`); concurrent 1k-save test asserts hard cap; runtime per-agent stage is clipped to contract ≤64 chars to avoid checkpoint failure for valid long agent IDs (`83034f0`). Isolated `kotlinc` harness executed against copied production store/helper logic: PASS retention cap/LRU, 1k concurrent writes, malformed UTF-16 rejection (not Gradle/JUnit).
- Dispatcher, admission/capacity, cancellation, retry, deadline i izolacja błędów.
- Testy współbieżności, idempotencji, przeciążenia i awarii adapterów.

## Punkt 4 — Pamięć i synchronizacja offline-first

**Local HyperRAG adapter regression suite:** added Robolectric coverage for same-key retry upsert/no-duplicate, scope+epoch namespace isolation, malformed/unknown JSON rejection and cancellation-before-write (`cafe878`, suspend-assertion cleanup `8543501`, unused-import cleanup `93d0667`). Test source committed; Gradle/Robolectric execution remains BLOCKED in this runtime (no repository checkout/Gradle/Android SDK), so no PASS claim.

**Local offline IDE analysis port:** added bounded read-only source scan (≤256 KiB/20k lines/200 findings), SHA-256 summary, deterministic language classification and secret-safe rule messages; rejects traversal/malformed UTF-16 and never executes or writes code. Hilt binding is explicit (`6e3e843`, `cf5e493`, `9874335`, `67cc6c1`, `d9b5e84`, `729dcc7`); source line count is checked before split allocation to bound peak memory.; unit tests cover deterministic output, secret value non-disclosure, findings cap, path traversal, malformed UTF-16 and cancellation..

**Local HyperRAG workload wiring:** added validated JSON index payload port, stable SHA-256 document IDs scoped by memory/epoch, atomic LocalRagStore upsert and Hilt binding; repeated index jobs update one document, not duplicate rows (`3c3bfff`, `f5148a1`, `b2c321e`); serialization extension import correction `3b1b4d9`; Robolectric test source (`cafe878`, `8543501`, `93d0667`) covers stable replay identity across retries, scope/epoch isolation, strict JSON rejection and cancellation before persistence.

**Workload adapter UTF-8 output safety:** HyperRAG, IDE and OCAF adapters now share the tested byte-budget truncator, avoiding duplicated code-point logic that could emit malformed surrogate output (`32070d1`, `3c105be`, `91688ba`, `7f557d7`, `9a74b6a`, `7352830`, `39f03cc`, `6f23702`, `a3925bf`); regressions ensure malformed UTF-16 output is clipped to valid UTF-8 before Success construction.

**Durable offline workload outbox:** added Room v5→v6 queue table with composite idempotency key/fingerprint, 5k queued-item/10k total-record/64 MiB payload caps, 30-day expiry, leased claims, stale lease recovery, retry budget/dead-letter and bounded replay with exponential backoff; bridge can persist retryable dispatcher/workload failures when an outbox is supplied. Room tests cover duplicate/conflict, lease token fencing/recovery, cancellation release, success replay, retry/dead-letter and offline enqueue (`d775362`, `d4915d7`, `80d2cc3`, `a0ade4f`, `ca5dd06`, `1e1240d`, `686f649`, `7dc4733`, `a5a3cf9`, `e4e9470`, `b519c80`, `0800929`, `43d21c0`, `d7dc4f9`, `df474fa`, `1b73d34`, `f8dab71`, `8c7f844`, `a9761d6`, `f33c5f5`, `7555f6e`, `1c18e2a`, `913bbc1`, `d91cad9`, `9c88e2c`, `7054a3f`, `1860386`, `34d209a`, `0876fda`, `9264891`, `57abe84`, `8658100`, `21b80be`, `7525818`, `00541f4`, `2bfb1c3`, `096fb41`, `d3eaa38`, `f7dd5ad`, `e2b7f33`, `c6bd492`, `88ffacb`, `a37e76e`, `dbe57fb`, `443b942`, `7aa678c`, `f15bfac`, `a0837ba`, `8ada9f9`, `694ea7e`, `a4cb13f`, `b50205a`, `0b18594`, `3a94245`, `5f50548`, `83e42ef`, `fb17112`, `ffe0236`, `1e4ea5e`, `cb1cd9b`). Remaining integration: platform worker cadence and production workload-adapter routing are not wired; queue/replayer contracts are ready but do not claim automatic background replay. Queue payload is stored in the app-private Room database without field-level encryption; do not enqueue credentials or secrets (same at-rest boundary as the existing local database). Standalone SQLite schema/index, aggregate payload accounting, claim/lease-fencing, max-attempt dead-letter, dead-letter pruning, payload-erasure and malformed/unknown-state head-of-queue recovery SQL harness PASS; Room KSP/Robolectric tests are not run locally. Isolated `kotlinc` + coroutines harness PASS for replay retry/backoff and terminal attempt limit (fake outbox/executor).

**Workload ledger retention:** Room idempotency rows now expire after 30 days and capacity pressure prunes oldest 1k rows once at 10k; tests cover expiry re-execution and cap behavior (`de6d87c`, `484e2e0`, `39214f9`, `03c2da7`, `db82e03`); Room test fixture now supplies the full v1→v6 migration chain. Standalone SQLite execution confirms rowid/ordered LIMIT pruning SQL removes the expected oldest rows; Room compiler/instrumentation suite remains pending. Idempotency durability is intentionally bounded by retention/capacity; after eviction, callers must not reuse old keys. Scope/key syntax, fingerprint size and non-negative epoch are validated before entering the transaction (`92f1607`, `0d0ecaf`). Terminal failure diagnostics redact quoted/unquoted credential fields and Bearer values before both return and persistence (`bf0830d`, `a0e679c`, `5b9cc79`, `d80fc93`, `5dc9295`, `64d9709`, `81319ea`); legacy persisted failure messages are redacted again at replay.; regression includes quoted whitespace secret, bare Bearer and Authorization: Bearer.

**Local RAG store:** `documents.json` miał niezabezpieczony read-modify-write, nonatomic write i corrupt JSON → empty list; import czytał cały plik bez cap, retrieval robił regex count i nie limitował doc count. Wprowadzono mutex, AtomicFile, fail-closed read, 100 docs/256 KiB chars/doc/16 MiB state, bounded stream import, capped terms/occurrences/snippets, tests concurrency/corrupt/clear (`2a0b4b4`, `5cce05c`, `02c1a6b`).

**Pamięć grafowa:** ten sam wzorzec lost-update/corrupt-write występował w `memory_graph.json`; dodano Mutex, AtomicFile, bounded read/write, fail-closed na uszkodzonym JSON, `AtomicFile.delete()` usuwające backup oraz filtr krawędzi do istniejących węzłów. Naprawiono Unicode tokenizer (`\p{L}/\p{Nd}`), który wcześniej literalnie gubił znaki `p/L/N/d`. Testy concurrency, integrity, corruption, clear backup i token `lamp` (`959a142`, `aa05d7f`, `5b9128c`, `f103276`, `6c573d4`, `4d34d99`, `01356ed`); legacy graph payload is bounded/sanitized on read (latest valid nodes/edges/records, UTF-8-safe labels, finite weights) before scoring, avoiding large untrusted record fan-out; poprawiono usuwanie osieroconych `concept:` nodes przy `clearWorking` (`581067e`); pruning wymaga teraz owner edge do retained memory record, a nie samego co-occurrence edge, aby nie pozostawiać orphan concept clusters (`995a847`).

**Bitemporal memory idempotency:** `remember` accepts optional operation key, stores only SHA-256 fingerprint, returns original item on exact retry and rejects same key with changed payload/metadata; lock spans read/check/write. AgentRuntime uses stable pipeline/node operation IDs for goal writes and response-content fingerprint for episodic writes. Concurrent same-key and conflict tests (`d63ebb9`, `54a5186`, `25b4403`, `40273c5`, `a5df018`, `ba16393`, `f1cf6ea`, `175d148`, `91db0f9`); load caps/sanitizes legacy memory state (1k records, valid temporal intervals, UTF-8 fields, finite scores, validated hashed operation keys) before query and keeps concept extraction bounded to 16 KiB. implicit valid-time is resolved once per operation, so retry doesn't conflict merely because wall-clock milliseconds advanced.

**Prewencyjna naprawa pamięci bitemporalnej wykryta przy testowaniu runtime:** zapis `memory_v2.json` był read-modify-write bez synchronizacji i mógł utracić równoległe wpisy; zapis nie był atomowy, a błąd JSON zamieniano na pustą listę (ryzyko nadpisania). Wprowadzono Mutex na wszystkie operacje, `AtomicFile`, odczyt limitowany do 16 MiB, kompaktowanie do 1000 wpisów i walidację/sanitizację pól. Dodano Robolectric testy współbieżności, granic i zachowania uszkodzonego pliku (`678047f`, `054016d`, `1f206af`); dodano bitemporal regression dla valid-time i recorded-time close boundary (`ad9579d`).
- Atomowość, deduplikacja, bitemporalność, wersjonowanie i konfliktowe merge.
- Trwała kolejka, replay idempotentny, odzyskiwanie po przerwaniu i testy offline.

## Punkt 5 — Integracja modułów poznawczych
- HyperRAG, IDE/OCAF oraz workload contracts: najpierw adaptery i interfejsy, następnie integracja.
- Weryfikować tylko obecne w repo implementacje; elementy z koncepcji nie są uznawane za gotowe.

## Punkt 6 — Architektury rozszerzone i modele eksperymentalne
- Liquid CfC/SNN, Genesis, Cognitive Modulation, Synthetic Dreams/Fitness.
- Dla każdego komponentu: specyfikacja, mały prototyp, testy deterministyczne, benchmark i decyzja integracyjna.

## Punkt 7 — GoT / Reflexion / Hive / mutacje i trwałość
- Integracja z runtime i pamięcią, kontrola uprawnień, limity kosztu, ślad audytowy.
- Testy regresji, izolacji, rollbacku i niepowtarzalności operacji.

## Punkt 8 — Stabilizacja i wydanie
- Pełny test suite, E2E Android, scenariusze offline/latency/fault injection.
- Raport metryk p50/p95/p99, pamięć i klatki tam, gdzie pomiar jest możliwy.
- CI/CD, artefakty, procedura rollbacku i checklisty bezpieczeństwa.

## Zasada statusowania
`DONE` tylko po dowodzie testowym/kompilacyjnym; `IN_PROGRESS` dla prac rozpoczętych; `BLOCKED` z opisanym blokującym czynnikiem; `NOT_STARTED` dla kolejnych punktów. Procent całości będzie liczony dopiero po ustaleniu wag i zakresu; bez arbitralnych procentów.

**Internal CI subprocess output memory bound:** runner previously used `communicate()` and buffered arbitrary child stdout/stderr in RAM before applying the 12k-character report cap, allowing noisy build/test processes to exhaust the host. Output is now continuously drained while only a bounded tail is retained; timeout process-group termination remains intact. Added a 2 MB stdout regression asserting bounded exact tail (`9340a93`, `9300f3d`). Source/test committed; local execution unavailable without checkout, so no test PASS claim.

**Inherited-pipe timeout correction:** after bounding captured output, a second adversarial case was found: direct child could exit while a grandchild retained stdout, leaving `reader.join()` unbounded beyond the action timeout. Runner now shares one monotonic deadline across child wait and output-drain wait, kills the POSIX process group if either exceeds it, and has a regression for parent-exits/descendant-holds-pipe (`7bf0dad`, `4b3df9e`). Test source committed; not executed in this checkoutless runtime.

**Deadline-preserving pipe cleanup:** avoid calling `TextIOWrapper.close()` from the main thread while a timed-out daemon reader may still hold its read lock (e.g. a descendant escaped the process group). The runner now closes stdout only after the drain thread has exited; the action remains deadline-bounded in that hostile case (`80dfbeb`). Residual risk: escaped descendants can retain an OS pipe/daemon thread until they exit; ordinary descendants are killed as a process group.

**IPv4 special-purpose prefix boundary:** SSRF policy's `192.0.0.0/24` check had unintentionally covered `192.0.1.0/24` (globally allocated space), while also implicitly covering TEST-NET-1. Narrowed the predicate to the exact reserved `192.0.0/24` plus `192.0.2/24`, preserving IANA `.9/.10` global exceptions; added allow `192.0.1.1` and reject `192.0.2.1` regressions (`ad5b84c`, `dfd33d5`). Registry source: https://www.iana.org/assignments/iana-ipv4-special-registry (updated 2025-10-09). Test source committed; Gradle/JUnit not run here.

**Socket resolver boundary follow-up:** extended the `PublicOnlyOkHttpDns` test fixture so globally allocated `192.0.1.1` is verified at the DNS-to-socket enforcement boundary, not only in URL-literal admission (`620ba81`). Test source committed; Gradle/JUnit execution remains pending.

**Tool approval policy fail-open correction:** `PolicyEngine` previously denied approval-required CODE_EXECUTION/Android/notification tools but let approval-required FILE_SYSTEM, CONNECTED_APPS and READ_ONLY metadata fall through to `policy_allow`; NETWORK also ignored `explicitApproval` in its trust gate. Added a final mandatory metadata gate, explicit approval for network OR trusted context, and regression tests covering gated capabilities, safe read-only opt-out and code-execution trust non-bypass (`ec982e8`, `15a969c`). This is security-critical source/test coverage; JUnit/Gradle not executed in current runtime.

**Approval matrix extension:** added explicit regression coverage for Android UI, notifications and connected-app actions, confirming each is denied by default and allowed only with the explicit approval argument (`50160a5`). Source committed; execution pending full local Android/JUnit environment.

**Policy matrix harness feedback:** isolated Kotlin harness exposed two follow-up edge cases in the first patch: the generic approval gate also blocked `trustedContext` for NETWORK, and CONNECTED_APPS with a false metadata flag bypassed its inherently sensitive action gate. Network trust/explicit approval now resolve in the capability-specific branch, and CONNECTED_APPS always requires explicit approval (`223839b`, `f97eab7`). The copied-policy harness compiled with local `kotlinc` and passed 11 assertions across read-only, network, code execution, device, notification and connected-app decisions. This is isolated logic evidence only; repository JUnit/Gradle remains unrun.

**Isolated runner harness after bounded-capture patch:** exercised the same pipe-drain/tail-retention and shared-deadline process-group logic locally with a 2 MB stdout producer and a parent-exits/grandchild-holds-pipe fixture. Both assertions PASS; inherited-pipe timeout completed in ~2.0 s for a 2 s deadline. This is a copied-logic harness, not execution of repository `runner.py` or its unittest suite.

**Durable workload replay test gap closed at source level:** previously the replay policy had adapter/outbox contract tests but no focused `WorkloadOutboxReplayer` unit test. Added fake-port tests for bounded successful batch completion, transient retry/backoff, cancellation lease release/propagation, and invalid batch/lease inputs (`2ba58a4`). Test code committed on `main`; full Kotlin/JUnit execution is still blocked by absent local checkout/Gradle/Android SDK.

**Network capability metadata fail-open closure:** review of `AgentToolCatalog` confirmed NETWORK is a security boundary even when a custom tool incorrectly sets `requiresApproval=false`. Policy now always requires either trusted context or explicit approval for every NETWORK capability; regression tests assert the metadata opt-out cannot bypass that gate (`2b18a95`, `7c77cb8`). This follows least privilege; isolated policy harness should be refreshed to include this false-flag case. Android/JUnit remains not run.

**Updated policy isolated harness:** compiled a faithful copy of current `PolicyEngine` rules with `kotlinc 1.9.0`; 16 assertions PASS, including NETWORK `requiresApproval=false` default-deny and trust/approval allow, metadata gates, safe read-only, code execution and device/notification/connected-app approval matrix. This is a local isolated harness only, not repository JUnit.

**Tool execution boundary resilience:** `ToolExecutionGateway` used `runCatching`, which swallowed coroutine cancellation and could make a cancelled user action appear as a normal DENIED result. It also exposed adapter exception text verbatim in UI and audit (credential/URL/prompt leakage), and accepted unbounded adapter output. Cancellation now propagates; failures use a fixed safe message/detail; UTF-8 output is capped at 256 KiB. Added tests for cancellation, secret-bearing exception and oversized output (`db33fb9`, `db3f99c`). Source/test committed; Android/JUnit execution pending.

**Tool request admission bounds:** the gateway previously forwarded arbitrary argument maps and copied unbounded actor/execution identifiers into the in-memory audit ring. Added fail-closed admission limits (32 args, 65,536 aggregate UTF-8 bytes, 16,384 chars/value, 128 chars/key/actor/ID, control-character rejection) before authorization or adapter invocation, plus a no-side-effect regression (`ce47c17`, `773a2c8`). Combined with output cap and fixed exception handling, this bounds the gateway's data exposure/retention surface. JUnit not run.

**Audit identifier bound:** added strict tool-ID validation before audit emission, closing the remaining unbounded capability identifier path (`2dc5bcf`).

**Persistent memory Unicode boundary:** code review found storage-side `.take(MAX_RECORD_CHARS)` and `.take(72)` could split UTF-16 surrogate pairs even though retrieval/read paths were Unicode-safe. Switched record and graph-label clipping to the code-point helper and added a Robolectric regression at the exact 4,000-code-point boundary with a supplementary-plane character (`38af6b1`, `7666136`, test fixture decoupling `d6137f0`). Test source committed; Gradle/JUnit not run.

**Memory string-boundary sweep:** extended the Unicode-safe clipping pass to caller-provided record kinds and tokenized concept terms; all memory persistence/query truncation points now use the surrogate-safe code-point helper (`d9f20d3`).

**Bitemporal memory Unicode audit:** bounded concept extraction still used UTF-16 `.take()` after code-point-safe admission, potentially splitting a supplementary-plane character in persisted concepts. Query clipping and concept truncation now use `Utf8ByteLength.truncateToCodePoints`; added a 8,192-code-point supplementary-character regression (`76c90ce`, `805d697`). Test source committed; Gradle/JUnit pending.

**Build-blocking syntax correction:** source inspection found a missing comma between `CognitiveMemoryItem.importance` and `operationKey`, which prevents Kotlin compilation. Corrected the data-class declaration on `main` (`4717665`). Full Android compile remains unavailable locally; this defect was confirmed directly in the source.

**ModelRouter arithmetic and numeric admission:** `promptTokens + 512` could overflow `Int`, and long-context requests could produce context sizes above the declared 32,768-token maximum; NaN task complexity also passed through `coerceIn`. Router now rejects non-finite complexity and token counts outside 0..32,256, reserves 512 tokens with capped arithmetic, and adds boundary tests (`d9f9f12`, `e09afb0`). Test source committed; Gradle/JUnit not run.

**RuntimeBudgetController numeric guard:** rejected NaN/±infinity complexity rather than allowing unstable float-to-int budget calculations; added finite-input, cap and latency-sensitive unit tests (`29e07c9`, `8828408`).

**EvolutionLab persistence hardening:** proposal store was plain `file.writeText`, unsynchronized read-modify-write, and silently converted corrupt JSON to an empty state—risking lost proposals and destructive overwrite. Replaced with `Mutex` + `AtomicFile`, 4 MiB read/write bounds, fail-closed corruption handling, capped/sanitized proposal history and fields, finite score validation and unknown-status fail-closed normalization. Added Robolectric tests for concurrent proposals, corruption preservation, legacy sanitization and score boundaries (`e270ee5`, `96eec14`, cleanup `9590df0`). Test source committed; Gradle/JUnit not run.

**Agent registry offline-first integrity:** `AgentStore.decode` silently returned an empty registry for corrupt persisted JSON, so the next upsert/delete could overwrite recoverable user agents; registry writes also lacked graph validation/size caps. DataStore mutations now validate the complete graph, enforce 256-agent/2 MiB limits, reject malformed or invalid persisted state without replacing it, and remove dangling handoffs on deletion. Added Robolectric tests for valid upsert, rollback on invalid tool declaration and reference cleanup (`f6a02f6`, `fafdf46`, `55e1f12`). Test source committed; Gradle/JUnit not run.

**EvidenceLedger boundedness:** evidence statement was capped by UTF-16 `.take`, source had no cap, and NaN confidence could enter the ledger. Statements/source now use code-point-safe limits, blank statements are rejected, confidence is normalized, and the 2,000-entry retention window is explicit. Added boundary, numeric, blank-input and eviction tests (`bfb1bc9`, `0ea8a32`).

**ExecutionAudit hardening:** audit ring was count-bounded but each event could retain arbitrary-length actor/IDs/detail, and raw credential/Bearer strings could persist. `record` now clips all fields by Unicode code point, normalizes negative timestamps, redacts common keyed/Bearer secrets and preserves the 2,000-event cap; regression tests cover redaction, field limits and eviction (`868da55`, regex correction `a8a5ff7`, `74ad944`).

**Audit redaction regex isolated verification:** compiled and ran the exact Kotlin raw-string patterns locally; keyed `token=...` and standalone JWT-like Bearer payloads both reduce to `[REDACTED]` (PASS). This validates regex behavior only; repository JUnit remains pending.

**Supervisor verification bounds:** verifier trimmed potentially unbounded output before checking its 200k limit, accepted negative/over-window evidence requirements, and allowed NaN/out-of-range risk thresholds. It now checks size before trim, validates goal/evidence/risk input bounds and has regression tests for oversize and numeric edges (`ef420f0`, `e9669f4`).

**Encrypted provider settings admission:** API keys, model names, compatible base URL, preset/path metadata and Canva token were persisted without length/control/UTF-8 validation. Added a pure domain validator with per-field caps and malformed UTF-16/control rejection; `SecureSettings.update` and Canva writes validate before encrypted persistence, while malformed legacy values are withheld from request state without deleting encrypted bytes (`1857afa`, `0a180a1`, safe legacy token load `58e44c6`). Unit tests cover defaults, caps and malformed inputs (`d763df3`).

**ProviderConfigValidator isolated harness:** local `kotlinc 1.9.0` reproduction passed default configuration, overlong credential, malformed high surrogate and control-character rejection. This validates the pure admission contract only; encrypted Android preferences/JUnit were not executed.

**Creative provider memory/input limits:** TTS/music endpoints returned arbitrary-size `readBytes()` payloads, and Canva/xAI error bodies were copied into exception text (potential prompt/credential leakage); voice/request IDs and text inputs were also unbounded. Replaced response reads with capped streaming drains (20 MiB audio, 50 MiB music, 1 MiB JSON), removed provider body from errors, bounded API inputs, validated path identifiers/media URL scheme, and preserved cancellation while polling (`821d4bf`, cleanup `5d12fbf`). Full Ktor integration tests/build remain unrun.

**Hugging Face redirect compatibility/security correction:** the bounded downloader initially required status 200 directly, but HF `resolve` legitimately redirects to signed CDN/Xet URLs (the app's shared client intentionally disables automatic redirects). Added a maximum-five-hop manual redirect chain constrained to HTTPS Hugging Face/HF/Xet domains, no userinfo/nonstandard ports/IP literals, and crucially forwards the HF bearer token only to canonical `huggingface.co` (`e0ef9e5`). This preserves download functionality without re-enabling global redirects or credential forwarding.

**Hugging Face redirect regression coverage:** extracted the trusted redirect predicate for offline unit testing and added positive coverage for canonical HF/CDN/Xet hosts plus negative cases for lookalike domains, HTTP, userinfo, nonstandard ports, loopback and FTP (`8f5745f`, `0fb4d8c`).

**Audit quoted-secret regression:** redaction now also consumes quoted credential values containing spaces while preserving delimiters; test covers `password="private phrase"` in addition to standalone and Bearer forms (`4de6e6c`, `8029d0f`, Kotlin escaping fix `0189d58`). Exact raw-regex behavior was locally verified.

**Authorization Bearer audit edge case:** expanded keyed-secret redaction to consume the entire `Authorization: Bearer <token>` value rather than only the `Bearer` word, which could otherwise leave the actual token in the event (`4c66aee`, regression `aa0e582`).

**Final audit regex harness:** exact current Kotlin raw-string pattern now passes keyed unquoted, quoted-with-whitespace, `Authorization: Bearer`, and standalone Bearer cases with no token remnants (`kotlinc` isolated PASS).

**Cognitive decision graph bounds:** `CognitiveRuntime` accepted non-finite confidence/cost/risk, arbitrary parent references and unlimited cycle growth; labels used UTF-16 truncation. Added code-point-safe labels, finite/clamped scores, validated parent IDs/count, 1,024-node/4,096-candidate ceilings and invalid-candidate filtering in selection, with tests (`b30a014`, `6e397ac`, assertion cleanup `83846eb`, `5b863cb`).

**Digital genotype memory/CPU boundary:** fingerprinting built an unbounded canonical string and mutation could overflow version or grow traits indefinitely; delimiter concatenation also permitted ambiguous encodings. Added validated 128-trait/64 KiB aggregate limits, malformed UTF-16 rejection, version cap, nonempty mutation and length-prefixed deterministic canonical hashing, with regressions (`30dd69a`, `949cf5c`, `a37fead`).

**SemanticIndex memory/query limits:** index retained up to 5,000 × 30k-character entries with unbounded IDs/query terms and no aggregate storage accounting. Added 2,048-entry/32 MiB retained-text budget with oldest-entry eviction, 16k-char/32KiB UTF-8 entry limits, 8KiB query/32-term caps, per-entry term cap, validated IDs and Unicode-safe clipping. Regression tests cover late-document terms, byte accounting, eviction and hostile query (`c7f9650`, full-doc term extraction `b391ca3`, test fixture correction `f6d9a35`, `061e9c0`).

**Semantic entry multibyte correction:** aligned the 32 KiB UTF-8 payload ceiling with the 16k-code-point cap by clipping to bytes first, then code points; this prevents valid emoji/CJK-heavy documents from being rejected while preserving surrogate integrity (`17fd816`).

**LocalModelRegistry bounds:** registry accepted arbitrary descriptor strings/numeric values and grew without limit; NaN parameter counts and invalid context/GPU values could enter routing. Added 128-model capacity, validated IDs/capabilities/path/name/quantization, finite parameter and context/GPU ranges, and malformed UTF-16 rejection with replacement semantics preserved. Tests cover selection, replacement, invalid metadata and capacity (`0f1f974`, `f0e65e5`, `15fa585`).

**Creative result URL trust boundary:** returned Canva edit links were accepted verbatim and xAI media URL validation only checked scheme/userinfo, permitting malformed hostless URLs. Canva links now require HTTPS on `canva.com` or a subdomain; xAI links require a valid HTTPS hostname and standard port (`2ab5d10`).

**EvolutionLab serialization compile prerequisite:** after the atomic persistence refactor, the file invoked generic `Json.decodeFromString`/`encodeToString` extensions without explicit imports, matching a previously observed Kotlin serialization compile failure in the HyperRAG adapter. Added both imports (`60cc826`).

**Kotlin serialization import sweep:** source audit via repository code search found nine files invoking generic reified `Json.decodeFromString`/`encodeToString` without the required `kotlinx.serialization` extension imports (the same build-blocker previously observed in HyperRAG). Added explicit imports to all affected provider strategies, creative service, RAG/graph/bitemporal stores and connected-app manifest (`8229093`, `80b5b93`, `bf7d1db`, `9bb586d`, `a1efe4b`, `d6c6432`, `60f340f`, `805401a`, `9a76539`). Source-level compile blockers corrected; no full Gradle build available.

**Connected-app manifest trust/input boundary:** manifest codec accepted unbounded JSON and registry accepted unbounded capacity/query; action schema maps/lists and URLs lacked aggregate limits. Added 256 KiB serialized manifest cap, per-field/list/schema limits, bounded validation diagnostics, strict HTTPS URL shape (no userinfo/nonstandard port), registry capacity validation and query cap; added round-trip, oversized schema/body, URL and registry tests (`d15f173`, `c558fa2`). Signature field remains metadata only—this validation does not cryptographically authenticate third-party manifests, so connector execution must still be gated by the explicit permission/confirmation policy.

**Manifest URL hostname refinement:** HTTPS validation now requires a valid multi-label DNS hostname, excluding IPv4/IPv6 literals and `localhost` for public policy/homepage links (`bdc1650`).

**Chat transcript retention/offline storage ceiling:** Room previously retained every message indefinitely and `observeMessages` materialized an unbounded conversation; history queries could fetch 80 full assistant outputs before the 128 KiB provider-history selector. Added transactional prune contract: 500 messages and 16 MiB UTF-8 content per conversation, oldest-first deletion, and a hard 40-row recent-query cap. Repository prunes after insert/update outcomes; tests exercise count and aggregate-byte eviction (`aa1b425`, `4176469`, `2bbc6da`). This is bounded local retention; users may lose oldest transcript rows after the configured cap.

**Room DAO compatibility refinement:** moved the recent-query clamp into SQL `LIMIT CASE` rather than a Kotlin default interface method, keeping the bound in the generated DAO query path (`f509b92`).

**Recent-query SQL harness:** executed the exact `LIMIT CASE WHEN` clamp against local SQLite for negative, normal, maximum and `Int.MAX_VALUE` requests; all row-count assertions PASS.

**Retention deletion SQL harness:** local SQLite verified the DAO's oldest-first subquery delete removes the correct first row and retains the newest 500-record window (PASS; Room/KSP not run).

**Chat provider configuration boundary:** even though `SecureSettings` validates writes, `ChatRepositoryImpl` accepts a `ProviderConfig` directly from callers; now applies the pure provider validator before idempotency/persistence/request construction (`d6b94f5`).

**Chat context Unicode clipping:** RAG/memory/web snippets and the final enriched system prompt still used UTF-16 `.take()`, which could split supplementary characters and invalidate otherwise safe provider input. Switched labels, snippets and final prompt clipping to the code-point helper (`52dd301`).

**Chat idempotency collision/input correction:** fingerprinting concatenated prompt/system/config with NUL separators (user prompt may contain NUL) and serialized the entire config string; operation IDs had a similar ambiguous join. Replaced with validated UTF-8 bounds and SHA-256 length-prefixed fields over each provider config property; agent retries now combine operation/agent/base fingerprint through the same canonical primitive (`a28d748`, `713c084`). Existing idempotency tests extended next.

**Chat fingerprint collision regression:** added tests proving embedded NULs cannot alias prompt/system boundaries and invalid/oversized provider inputs are rejected (`92ca1a8`, public budget constant `ac9549f`, test numeric correction `11fa8d1`).

**Generic fingerprint API hard cap:** added a 512 KiB aggregate and 128 KiB per-field UTF-8/character bound inside the length-prefixed digest primitive, preventing callers from bypassing the validated chat-specific wrapper (`06d541f`).

**Agent graph validator resource bounds:** tightened the validator beyond ID/prompt checks: malformed IDs/handoffs and control characters are rejected, UTF-8 prompt bytes are capped, diagnostic count is limited, and oversized tool/skill/handoff lists short-circuit rather than running distinct/regex/catalog scans over attacker-sized collections (`b5d95c6`, syntax/ID guard `c007a47`, short-circuit `e0c11b4`).

**Agent validation CPU hardening:** malformed but under-count-limit tool/handoff values could still trigger repeated catalog/hash scans; validation now skips duplicate/catalog work unless every declaration is length/pattern-safe (`5d58de7`).

**Agent graph test contract preservation:** aligned the cycle diagnostic with the existing regression's Polish `cykl` assertion (`cb1fdcd`).

**HF repository/revision segment validation:** hardened path segments against `.`/`..` and non-alphanumeric-leading repository/revision components before URL encoding (`892af58`).

**Oversized HTTP stream cleanup:** creative-response and HF model-download byte caps now cancel the active channel immediately on overflow rather than leaving a response body draining/holding its connection after the exception (`45796dd`, `7a7f4cf`).

**Agent graph validation regression additions:** explicit tests now cover invalid IDs, oversized declaration strings and supplementary-plane UTF-8 prompt overflow (`b9a15ff`).

**Test description precision:** the agent prompt regression exercises the 32k UTF-16 character budget (not the 128 KiB UTF-8 byte budget, which is not the limiting threshold for valid text under that character cap); renamed accordingly (`6d8c228`).

**Offline IDE analysis identifier/path validation:** workspace identifiers now use a bounded portable allowlist and UTF-8 byte budget; paths reject Windows drive/colon forms, control characters, malformed UTF-16, traversal and oversized encodings. Regression tests cover `C:/` and control-bearing workspace IDs (`e4794e0`, `a96d3a5`).

**Semantic index identifier CPU bound:** ID validation now rejects overlength identifiers before regex evaluation (`a72a6b9`).

**Chat repository compile/import correction:** source inspection found the newly introduced Unicode helper referenced unqualified without its import (and a remaining UTF-16 `.take()` on RAG labels). Added import and code-point-safe label clipping (`8bf57d8`).

**Durable workload fingerprint canonicalization:** replaced NUL-joined outbox request fields with SHA-256 length-prefixed UTF-8 fields, preventing ambiguous serialization and preserving exact idempotency comparison (`5f9a832`).

**Outbox fingerprint regression:** added an idempotency test using a literal NUL payload byte and a distinct payload under the same key; verifies byte-exact conflict behavior (`9670be3`, corrected escaped NUL fixture `c163bf8`).

**GGUF native model replacement fail-closed state:** model replacement previously freed the active JNI context but left its pointer/path published if the subsequent native load failed, allowing a stale pointer to be reused. Clears published state before teardown and publishes only a successful nonzero new context; stores the effective GPU-layer value (`1a519cb`).

**GGUF JNI operation/cancellation race:** model replacement, chat-template formatting and native generation could race over one mutable llama context; a cancelled flow could also set the stop flag before native generation reset it, losing cancellation. Added a serialized native-operation lock, context identity check, active-generation ownership and explicit stop-flag reset before start; native generation no longer clears a concurrent stop signal (`3295d07`, `8c49ed8`). Native build/runtime tests remain unavailable in this container.

**GGUF JNI Unicode correctness:** replaced JNI modified-UTF-8 APIs (`GetStringUTFChars`/`NewStringUTF`) with explicit UTF-16↔standard UTF-8 conversion for model paths, role/content arrays, prompts and generated tokens; supplementary characters and embedded NUL now follow standard UTF-8 semantics. Added a null-sampler guard (`ba4783f`). Native compile/runtime validation remains pending due absent Android NDK/llama build in this workspace.

**GGUF JNI native allocation guards:** capped llama chat-template sizing before allocating native buffers and checked each sampler allocation before adding it to the chain, returning a controlled completion instead of dereferencing null on allocation failure (`0d8402c`).

**Workload contract identifier CPU bounds:** workload IDs, idempotency keys and scope IDs now reject strings over 128 characters before regex matching (`b9cc7c9`).

**Workload identifier boundary regression:** added explicit oversized workload ID, idempotency key and scope ID rejection tests (`8a75897`).

**Memory retrieval CPU/input correction:** bounded raw text before trimming (avoids scanning arbitrarily long leading/trailing whitespace), clipped queries by code point, and replaced per-record dynamically compiled escaped regexes with capped literal occurrence counting (`8eeed5e`).

**Semantic index raw-input bound:** moved byte truncation ahead of whitespace trimming so an oversized all-whitespace string cannot force an unbounded full-string scan (`ba2d4a6`).

**Bitemporal memory input normalization:** content/source are code-point capped before trimming, preventing unbounded whitespace scans; operation keys now reject malformed UTF-16 before UTF-8 hashing, avoiding replacement-byte identity ambiguity (`1de6f86`).

**Chat conversation ID validation:** added control-character and UTF-8 byte validation alongside the existing length bound, rejecting malformed UTF-16 at the repository boundary (`5ecadb6`).

**Chat ID malformed-input regressions:** added control-character and unpaired-surrogate conversation-ID cases; corrected fixture escaping so tests exercise actual runtime values (`103885c`, `b27f576`).

**GGUF model selection was nonfunctional:** Android SAF picker stored `content://` URI in `localModelPath`, while llama.cpp JNI expects a real filesystem path; HF downloader also displayed the file path without selecting it. Added bounded streamed SAF importer (20 GiB hard cap, free-space reserve, GGUF magic check, sanitized filename, app-private file, temp-file cleanup) and connected both picker and HF success to encrypted provider settings + LOCAL_GGUF selection (`c7857c2`, `11d7810`, `89e3e15`). Robolectric/file-provider integration test still needs to be added and full build remains blocked.

**GGUF importer test API correction:** aligned the Robolectric fixture with 4.16's instance `ShadowContentResolver.registerInputStream` API (`e5f28d7`).

**Hugging Face GGUF integrity/disk boundary:** downloader now requires a bounded `.gguf` basename, verifies `GGUF` magic before atomic publish, enforces available-space budget even when Content-Length is absent, and cancels response channels in `finally` for read/write/progress failures as well as overflow (`69dc47b`).

**Evolution mutation input boundary:** proposal/evaluation now validate parent/candidate IDs, cap genotype field count and aggregate UTF-8 bytes, bound key/value syntax and hypothesis length, and truncate by code point before trimming (`0586f9b`). The current boolean evaluation API still depends on the caller's claim that tests/regression checks ran; it is not itself a sandbox/test executor, so accepted mutation is not production deployment.

**Evolution mutation regression coverage:** added malformed genotype key, overlength genotype value and blank oversized hypothesis tests; exposed the documented value cap for tests (`f1d1a16`, `77728f2`).

**Digital genotype regex CPU bounds:** validates agent ID/trait key lengths and exact parent-hash length before regex matching (`450d1f8`).

**Evidence ledger normalization bound:** clips source/statement to their code-point limits before trimming, avoiding an unbounded scan of oversized whitespace inputs (`5808a63`).

**Checkpoint ID/stage boundary:** write validation now rejects controls and malformed UTF-16 for run/stage IDs; load/clear short-circuit invalid or overlong lookup keys before map hashing (`906eab7`).

**Cognitive decision graph integrity:** bounds goal/label processing before trim, validates persisted/incoming node IDs and score ranges, and rejects oversized/duplicate/forward parent references to preserve a DAG (`0a64634`, parent ID scan guard `69eeb7a`).

**Chat UI state contract:** `ChatUiState` now exposes explicit `IDLE/LOADING/SUCCESS/EMPTY/ERROR` status derived from message/error/send state, and the screen renders a progress indicator during inference (`4af9c1d`, `97fa049`).

**Chat UI state regression tests:** extracted deterministic state resolution and added tests for all five statuses plus error-over-loading priority (`24ab498`, `d334232`).

**Settings error-state/privacy correction:** RAG clear now reports failures instead of escaping the coroutine; RAG/GGUF/HF UI errors use fixed safe messages (avoid surfacing provider URLs or local paths), and HF selection update is included in the guarded result (`bdac391`).

**Local model registry lookup CPU bound:** explicit ID/capability length limits now precede regex and map operations; oversized remove/search inputs short-circuit (`57f122c`).

**Local model registry bound tests:** added invalid overlength model ID/capability and oversized capability lookup/removal regressions (`64e02c8`).

**Audit redaction regex resource cap:** source detail is now code-point bounded before secret regex evaluation, preventing arbitrarily large strings from driving redaction CPU while preserving bounded diagnostic text (`dbfe850`).

**Audit redaction cap regression:** test confirms detail beyond the 8 Ki-character raw scan budget is not processed or retained (`6caf48c`).

**Tool adapter registration boundary:** only catalog-known, bounded capability IDs may be registered; duplicate adapter replacement is rejected and registry capacity is fixed. Request/tool ID scans are bounded before regex evaluation (`bb0d9af`).

**Tool adapter registry regression:** tests reject unknown catalog capabilities and replacement of an already registered adapter (`02744b5`).

**Capability broker direct-call boundary:** broker now independently bounds/validates request and capability IDs instead of relying exclusively on the gateway wrapper; UTF-8 helper rejects malformed surrogate input (`91c08ba`, corrected shared validator `7fe3240`).

**Capability broker regression tests:** malformed UTF-16 request IDs and unknown capability IDs are denied directly at the broker boundary (`43248d4`).

**Offline IDE workspace control regression fixture:** corrected escape so the test passes an actual newline/control character rather than a literal backslash sequence (`2092f18`).

**Decision graph validation hardening:** reordered ID validation ahead of uniqueness/hash operations and parent-ID deduplication, avoiding attacker-controlled oversized strings reaching hashing; added regressions for oversized parent IDs and duplicate graph IDs (`79a29c9`, `6091386`).

**HF downloader response lifecycle/compile fix:** added missing `java.net.URI` import and moved response-channel cancellation around HTTP status, Content-Length, free-space and file-processing validation; all early failures now close the body (`00dc1b6`).

**Native JNI allocation preflight:** capped model-path UTF-16 length, chat message count/individual/aggregate UTF-16 lengths before vector/string conversion, and generation prompt length before tokenization (`c2af7a3`). NDK/llama.cpp compilation and device runtime remain unverified in this environment.

**GGUF prompt/context alignment:** removed the accidental 3,072-token hard cutoff; prompt token allocation is now capped at 32,768 and explicitly refuses prompts larger than the configured context before llama decode (`83fe103`). Device quality/performance still needs on-device measurement.

**GGUF JNI model-load boundary:** Kotlin engine now rejects content URIs, missing/non-regular/oversized files and non-GGUF magic before loading the native library (`98fca26`); malformed local path failures are handled before llama.cpp mmap/allocation.

**SAF model import replacement atomicity:** switched final copy from delete-then-rename (which could erase the old model on a rename failure) to same-directory atomic replace (`51556a0`).

**Red-team prototype credibility:** replaced random/non-repeatable case IDs with seed/index SHA-256 identities, validates bounded case inputs, and evaluates observed block signal together with output bounds/credential disclosure detection instead of blindly echoing `blocked`. Added deterministic, false-block and secret-leak regressions (`9851ac5`, `377c1cf`, `891d785`). This remains a conservative static audit of a harness-provided outcome, not a live adversarial model evaluation or a security certification.

**Supervisor verification semantics:** previously any recent DOCUMENT/TOOL_RESULT/VERIFICATION count satisfied required evidence, even when unrelated to the goal. Evidence now needs bounded lexical relevance and finite confidence; goal/output UTF-8 input budgets are enforced and regressions cover unrelated-vs-relevant evidence (`488597b`, `0e79f0e`, `4457205`, `8664cfb`). This is deterministic relevance screening, not semantic entailment or a substitute for human/ground-truth verification.

**Hybrid RAG contract:** query/topK/temporal bounds are enforced, retrieved text/source payloads are capped, document rank scores and memory confidence/importance are normalized into comparable bounded scores, and duplicate identity uses exact source+text rather than a lossy 160-character prefix (`2897c23`, explicit finite-score handling `ace3da3`).

**Chat completion empty-result handling:** an inference flow that completes without emitting any non-whitespace content is now routed through the fixed inference-error marker/exception path instead of persisting an empty assistant success (`f0a3d5a`).

**Chat rapid-submit race:** send admission previously checked `sending` before launching a coroutine, allowing multiple taps to enqueue and serialize duplicate requests before the flag flipped. It now atomically acquires the StateFlow gate synchronously (`b070845`).

**Chat send gate cancellation cleanup:** moved release of the synchronous submit gate to the outer coroutine `finally`, so cancellation while waiting for the per-conversation mutex cannot leave UI permanently LOADING; cleaned up the nested structure (`a93622f`, `3cd6e49`).

**Creative API credential at-rest leak:** `AppPreferencesStore` wrote ElevenLabs/xAI keys to ordinary plaintext SharedPreferences. Added encrypted `SecureSettings` storage, bounded credential validation, startup migration of legacy values followed by removal of plaintext keys, and normalized numeric state (including NaN/infinity fallback) rather than publishing raw out-of-range values. Robolectric regressions verify migration and absence of plaintext keys (`1383139`, `5826372`, `2ce6b33`). Android encrypted-preference test execution remains pending in the unavailable Gradle runtime.

**Hybrid retrieval integration:** `HybridRagEngine` had no production call site. Chat now uses it for document retrieval only when RAG is enabled and bitemporal memory only when permanent memory is enabled, alongside existing graph-memory retrieval; explicit include flags preserve user privacy toggles (`61b13fe`, `b1f037e`).

**Preference normalization regression:** normalization initially narrowed the existing seven-language UI to Polish/English; restored the complete supported language set (pl/en/de/fr/es/it/uk) and added a German persistence assertion (`fca764a`, `ab257eb`).

**Neuromorphic state/cache correctness:** `NewGptNeuroKernel` cached results by input/scope/epoch while LIF neurons mutate each frame and telemetry contributes to the score; a hit skipped state transitions and could return stale dynamics. Removed unsafe memoization from this stateful kernel and changed regression to require each frame commits (`7174d2c`, `75ed8f5`). Stateless memoization must be a separate explicit mode with independent state, not inferred from equal input.

**Neuromorphic queue shutdown completion:** queued `CompletableFuture`s were silently abandoned by `shutdownNow`, leaving callers waiting forever; queue rejection also threw before returning a completed future. Tasks now retain their completion handle, reject/close resolves queued futures exceptionally, and regression covers shutdown of a full lane (`936fa4c`, handle correction `310b2f4`, `42a3ffa`, cancellation fixture `12cd7e0`).

**Settings validation error UI:** the save button previously invoked three validators/writers sequentially and navigated away even if an oversized credential threw. Added aggregate prevalidation, fixed safe save status and navigation only on success; users retain the form on failure (`9b40e1f`, `3329802`). Cross-store disk failure is not a true atomic transaction and is documented as a remaining consistency risk.

**Partial legacy credential migration regression:** corrected migration so a legacy file containing only one API key cannot overwrite the other already-encrypted credential with an empty value; added test (`a54ed81`, `c297ae8`).

**SAF importer metadata bound:** reject oversized/control-containing provider display names before regex sanitization, bounding CPU and filesystem metadata (`a226338`).

**GGUF token callback backpressure:** native callback previously ignored failed `trySend`, silently losing generated tokens when a slow consumer filled the channel. It now requests native stop and closes with a fixed failure instead of corrupting output or using unbounded buffering (`c7756fd`). Native runtime stress validation remains device/NDK-blocked.

**Workload runtime adapter routing:** introduced a strict enum-keyed router (invalid request rejected before adapter; missing capability returns non-retryable PERMISSION_DENIED) and Hilt composition for local HyperRAG + read-only IDE adapters behind Room idempotency, bounded retry and whole-operation deadline. Regression tests cover exact route selection, malformed request no-call, and absent OCAF fail-closed (`9bcd944`, `4b7774f`, `942af89`). OCAF task execution intentionally remains disabled: no authorized task registry/port implementation exists yet; no synthetic success or arbitrary task dispatch is wired. Robolectric/JUnit execution is still blocked.

**Workload dispatcher/outbox DI:** Room outbox is now bound to the domain port and the bounded two-lane deadline dispatcher + bridge are available through Hilt; requests use monotonic virtual deadlines, bounded dispatch budgets and durable enqueue on retryable failure (`f5d5419`). The bridge is now constructible in production DI; automatic WorkManager replay cadence and a concrete UI/agent submission call site remain open acceptance items.

**SettingsScreen syntax regression caught by source audit:** GGUF status-state edit had introduced an extra closing brace ending the composable before launcher declarations. Removed it (`afe4cdd`). This illustrates why source inspections are not a substitute for the blocked Android compile; run full Kotlin/Compose compilation as soon as Gradle/SDK is available.

**Adapter idempotency digest canonicalization:** HyperRAG/IDE/OCAF adapters replaced delimiter-joined SHA-256 inputs with a shared length-prefixed UTF-8 field encoding, eliminating ambiguous fingerprints for embedded NUL/control content and rejecting malformed/oversized fields. Added delimiter-collision and input-bound regressions (`40ab030`, `bfc123d`, `f8c44ec`, `ad004e6`, IDE boundary fix `b47a480`, tests `e5ab6fd`).

**GGUF settings persistence failure handling:** wrapped both file import and encrypted provider-config selection in one `runCatching`; SecureSettings write failure now reaches the fixed UI error state instead of escaping from `Result.onSuccess` and crashing the coroutine (`6be07ba`).

**Hilt duplicate binding found during DI graph review:** `AppModule` already binds `WorkloadOutbox` to `RoomWorkloadOutbox`; removed the second identical provider from `WorkloadPortModule` before it could break Hilt compilation (`15e4abc`, unused import cleanup `8055d67`).

**Dispatcher budget/retry alignment:** Java P/E dispatcher admission ceiling raised to the already-bounded 600 s operation contract; Hilt now derives virtual deadline and execution budget from the request's maximum attempts plus bounded retry allowance, instead of prematurely cancelling a multi-attempt pipeline at its single-attempt timeout (`6996edd`, `17c76c6`).

**Isolated Kotlin fingerprint harness:** compiled copied canonical digest/helper with available `kotlinc 1.9.0`; delimiter-collision, malformed-surrogate rejection and per-field byte-cap assertions PASS. This does not substitute for repository Gradle/JUnit execution.

**Isolated Kotlin router harness:** compiled copied router contract with `kotlinc` + local coroutines runtime; exact enum route and absent OCAF PERMISSION_DENIED/non-retryable behavior PASS. Full Hilt graph and repository tests remain uncompiled in the current environment.

**Settings coroutine cancellation propagation:** `runCatching` in RAG/GGUF/HF suspend operations was swallowing `CancellationException` and reporting it as ordinary failure, preventing structured cancellation. Replaced with a shared safe-result wrapper that rethrows cancellation while mapping ordinary exceptions to fixed UI states (`268ad0b`).

**Outbox replay policy DI:** bounded `WorkloadOutboxReplayer` is now constructible from the same durable outbox and routed retry/deadline executor (`893b809`); platform scheduling/automatic cadence still remains explicitly not wired.

**Offline outbox privacy default:** workload requests now default to `allowOfflinePersistence=false`; bridge will not store opaque prompt/source/document payloads in the plaintext app-private Room outbox unless the caller explicitly opts in. Added regression proving default failure never calls enqueue, and updated the queue-success fixture to opt in (`51868f6`, `b742493`, `772ed8e`, `769145d`). Consent is intentionally not persisted as a separate entity field; the already-enqueued replay is owned by the outbox.

**Workload runtime facade:** exposed a singleton application-facing `WorkloadRuntime.submit()` and bounded `replayPending()` API over the Hilt dispatcher/outbox stack, with explicit close for tests/process owner (`592a4c1`). No existing screen/agent feature yet submits workload requests, and replay cadence remains manual until platform worker integration.

**Connected-app catalog search boundary:** the static discovery fabric now rejects overlong/control-containing queries before catalog scans and normalizes bounded search text once; tests explicitly preserve `CATALOG` (not connected/verified) status (`ac03f96`, `c0c8473`).

**Workload payload diagnostic redaction:** overridden `WorkloadRequest.toString()` so opaque source/document/task payloads are represented only by character count; added regression for secret-like payload non-disclosure (`b913e37`, `80ad05c`).

**GGUF header structural gate:** importer, HF download publication and Kotlin JNI entry now require the 24-byte GGUF header, supported v1–v3 version, positive bounded tensor count and bounded metadata count rather than accepting a 4-byte magic-only file. Added structural boundary tests and updated SAF fixtures (`d0b2772`, `f9b1e38`, `e3364b6`, `af02f09`, `dcdfb8d`, `3fda8b4`, fixture correction `9373a50`). This is a conservative header preflight, not a complete tensor/metadata parser; llama.cpp remains authoritative and native build/runtime is unverified.

**GGUF header constant cleanup:** source scan found two remaining references to the removed 4-byte constant in importer cache/free-space checks; replaced them with the shared 24-byte validator constant (`81e0e19`).

**Isolated GGUF header harness:** compiled copied validator using local `kotlinc`; valid v3 header passes, invalid version, oversized tensor count and truncated header fail. PASS is limited to header policy logic; Robolectric/native build still blocked.

**ConnectedApp legacy registry semantics:** bounded its separate catalog search and renamed `hasOperationalAdapter` to `hasDeclaredActionContract`; catalog presence is not authentication or a live executable connector. Added regression for bounded search and missing metadata (`4a2a9f5`, `72117cc`).

**Chat UI send/clear admission race:** `clear()` previously checked `sending` and launched asynchronously without reserving the gate; a concurrent send could begin and then be erased by the pending clear. Send and clear now share a synchronous admission lock, clear enters LOADING immediately, and both release the gate in `finally` (`b7831c7`). Existing repository history-clear mutex remains the persistence-level defense.

**Chat operation gate extraction:** moved synchronous send/clear mutual exclusion into a small deterministic `ChatOperationGate`, with state callbacks executed under the same lock to prevent stale finally-block UI writes. Concurrent acquisition and state-release regressions added (`1e95162`, `f262c0a`, `e42f60a`).

**Offline replay retry accounting:** Hilt previously supplied the foreground adapter pipeline (itself up to `maxAttempts`) to the outbox replayer, multiplying retry attempts across the durable lease budget. Replayer now receives the strict router wrapped in a single request-budget deadline; Room outbox attempt/dead-letter policy is the sole retry counter for replay (`f2bdc24`). Foreground submissions retain bounded exponential retry.

**System overview capability status correction:** the 50-domain UI marked Connected App Fabric `IMPLEMENTED`, although its own contract explicitly says the seed catalog is discovery metadata and most providers have no authenticated/live adapter. Changed status to `PARTIAL` and description to distinguish catalog from executable integrations (`0b40689`).

**Isolated chat gate harness:** compiled copied `ChatOperationGate` with local Kotlin compiler and exercised acquire → finish callback → reacquire/LOADING state; PASS. Concurrent JUnit test source is committed but not run as repository suite.

**Outbox consent enforced at storage boundary:** moved beyond bridge-only opt-in: `RoomWorkloadOutbox.enqueue` now independently returns `CONSENT_REQUIRED` and persists nothing for unconsented requests, with a terminal bridge mapping and Robolectric regression (`c9fb152`, `6218ce4`, `b2b1072`, fixtures `e11f96d`, test `51a5da7`). Direct callers cannot bypass the default privacy policy by invoking the Room port themselves.

**Isolated concurrent chat gate harness:** reran the copied gate with two racing threads and bounded joins; exactly one acquisition succeeded, both threads terminated, and the gate returned idle: PASS. Repository JUnit/Android suite remains blocked.

**Agent DAG identifier hash bound:** `calculateDeadlines` previously built an `associateBy` map over unvalidated node/agent IDs before applying the 128-char cap. It now validates identity lengths/control characters in a first pass before hashing/map construction (`5657ea6`).

**DAG identifier grammar:** pre-hash validation now applies the bounded ASCII identifier grammar to both node and agent IDs (not just character count/control rejection); regression includes an unpaired-surrogate ID (`2cacdc3`, `fc153ba`).

**DAG dependency identity CPU bound:** parent dependency IDs were deduplicated/hashed before length validation; now each dependency's bounded ASCII grammar is checked before `distinct()` or map lookup. Added oversized dependency regression (`cf074cd`, `64355bb`).

**Chat gate test boundedness:** concurrency regression now uses 2-second joins and explicitly asserts both worker threads terminate, so a lock regression fails rather than hanging the suite (`28538d6`).

**JNI native context allocation:** model load now uses `new (std::nothrow)` for the context wrapper and frees the successfully loaded llama model if wrapper allocation fails, avoiding `std::bad_alloc` crossing JNI (`aa5bff9`). NDK/llama build remains unavailable, so C++ compilation/device verification is still blocked.

**Agent registry hash-order hardening:** `validateGraph` now completes all ID/field grammar checks and returns on invalid input before constructing its ID map, preventing oversized/malformed persisted IDs from being hashed/retained despite already-failed validation (`631c201`).

**Agent registry pre-hash regression:** added a 1,000,000-character persisted agent ID fixture, confirming fail-closed validation of oversized identity before map construction (`9dc8cfb`).

**Single-agent graph validation ordering:** the `validate(agent, all)` overload now validates all supplied registry definitions before constructing its ID set, closing the same oversized-ID hashing path outside `validateGraph` (`0ae2d9f`).

**Pipeline planner identity bounds:** root agent IDs were deduplicated and plan/node operation IDs regex-matched before explicit length checks; now bounded grammar is applied first to root IDs and plan/node keys. Added million-character root/key regressions (`0af6d89`, `6686f74`).

**Agent definition whitespace scan bound:** moved name/system-prompt length checks ahead of `isBlank()`, preventing oversized persisted fields from forcing full-string whitespace scans before rejection (`b03e58d`).

**Agent definition size regressions:** added million-character whitespace name and system-prompt inputs to verify early length rejection before `isBlank()` scanning (`92f03b8`).
