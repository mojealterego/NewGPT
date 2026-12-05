# NewGPT — roadmap realizacji (stan na 2026-12-05)

## Reguła prowadzenia
Realizacja liniowa: zamykamy etap i jego kryteria akceptacji przed rozpoczęciem następnego. Wszystkie zmiany wyłącznie na `main`. Zakaz tworzenia gałęzi i usuwania istniejących plików. Statusy oznaczają dowody w repozytorium, nie deklaracje.

## Punkt 1 — Powtarzalna, bezpieczna walidacja repozytorium
**Status: w toku.** Repo zawiera lokalny runner CI, konfigurację działań, testy kontraktowe i raport JSON; ostatnie commity obejmują atomowy zapis raportu, test współbieżności, wynik maszynowy i metadane rewizji.
- [x] Runner niezależny od GitHub Actions.
- [x] Testy runnera offline (stdlib).
- [x] Gradle JVM/domain tests oraz debug build zdefiniowane w pipeline.
- [x] Deploy na urządzenie tylko po jawnej zgodzie.
- [ ] Uruchomić cały pipeline na środowisku z JDK/Android SDK/Gradle i utrwalić PASS/FAIL/BLOCKED (GitHub Actions run 604 zakończony failure bez dostępnego śladu kroków).
- [x] Walidacja ścieżek konfiguracji i raportu ogranicza zapis/odczyt do katalogu repozytorium (potwierdzono w runnerze).
- [x] Raport zawiera rewizję Git; nieznany status akcji jest teraz klasyfikowany fail-closed (zmiana i test dodane, test wykonawczy oczekuje na uruchomienie).
**Ostatnia praca:** commit `8b63c66` wymusza FAIL dla nieznanych statusów; commit `1f1d1be` dodaje regresję tej reguły. Poprzednie commity wprowadziły atomowy zapis i test współbieżności raportu.\n\n**Aktualny dowód GitHub:** run `47447326306` dla commit `5fca1b0` zakończył się `failure`, ale API nie zwróciło kroków ani logów joba. To nie dowodzi awarii testów kodu; diagnoza runnera pozostaje nierozstrzygnięta.\n\n**Kryterium zamknięcia:** testy runnera PASS, testy JVM i build zakończone lub jawnie sklasyfikowane jako BLOCKED z konkretnym brakiem narzędzia; raport spójny i bez wycieku sekretów.

**Najnowsza poprawka w toku:** runner nie opiera już exit code na osobnej, niepełnej agregacji statusów; po wykonaniu wszystkich akcji kod procesu wynika z `summary.result`, więc każdy status spoza kontraktu wymusza FAIL także na poziomie procesu. Dodano test `test_main_exit_code_fails_closed_for_unknown_status`. Commit: `9e11617` (runner), `bb70ab9` (test). Weryfikacja wykonawcza oczekuje na CI; nie oznaczono testu jako zaliczonego.

**CI dla aktualizacji:** run `47460020657` (run #607) został przyjęty i pozostaje queued w chwili ostatniego odczytu. Poprzedni run #604 wykazał job zakończony po ok. 3 s, bez runnera, bez kroków i bez logów; adnotacja check-run ma zostać zdiagnozowana, jeśli API udostępni ją w kolejnych odczytach.

## Punkt 2 — Audyt bazowy aplikacji i kontraktów domenowych
- Zmapować moduły, publiczne API, zależności i aktualne testy.
- Ustalić stan kompilacji, testów i błędów bazowych.
- Uzupełnić brakujące testy krytycznych kontraktów; bez refaktoryzacji poza zakresem punktu.

## Punkt 3 — Runtime/agent orchestration
- Dispatcher, admission/capacity, cancellation, retry, deadline i izolacja błędów.
- Testy współbieżności, idempotencji, przeciążenia i awarii adapterów.

## Punkt 4 — Pamięć i synchronizacja offline-first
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
