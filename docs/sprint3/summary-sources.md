| Сценарий | Условия | Стратегия | Ответ (топ-1) | AC@1 | AC@3 | Причина@1 | Вход. токены, медиана | Запросы | Время, с (медиана) | Ссылки: есть · по теме | Ошибки |
| quote-pod-failure | обычные | S1 | payment | 0/1 | 1/1 | — | 0 | 0 | 1.9 | — | 0 |
| quote-pod-failure | обычные | S2 | quote | 1/1 | 1/1 | 0/1 | 7652 | 1 | 8.4 | 13/13 · 0/13 | 0 |
| quote-pod-failure | обычные | S3 | quote | 1/1 | 1/1 | 0/1 | 1598 | 1 | 7.0 | 29/29 · 22/29 | 0 |
| quote-pod-failure | обычные | S4 | quote | 1/1 | 1/1 | 0/1 | 2126 | 1 | 6.3 | 36/36 · 22/36 | 0 |
| quote-pod-failure | обычные | S5 | payment | 0/1 | 1/1 | 1/1 | 59407 | 9 | 30.6 | 41/41 · 26/41 | 0 |
| quote-pod-failure | обычные | S6 | checkout | 0/1 | 1/1 | 0/1 | 96318 | 7 | 31.9 | 17/17 · 15/17 | 0 |
| quote-pod-failure | без k8s | S1 | shipping | 0/1 | 0/1 | — | 0 | 0 | 1.5 | — | 0 |
| quote-pod-failure | без k8s | S4 | quote | 1/1 | 1/1 | 0/1 | 2046 | 1 | 6.5 | 22/22 · 0/22 | 0 |
| quote-pod-failure | без k8s | S5 | quote | 1/1 | 1/1 | 0/1 | 87918 | 10 | 29.0 | 29/29 · 18/29 | 0 |
| quote-pod-failure | без logs | S1 | shipping | 0/1 | 0/1 | — | 0 | 0 | 0.3 | — | 0 |
| quote-pod-failure | без logs | S4 | quote | 1/1 | 1/1 | 0/1 | 2003 | 1 | 5.3 | 25/25 · 9/25 | 0 |
| quote-pod-failure | без logs | S5 | quote | 1/1 | 1/1 | 0/1 | 66387 | 9 | 28.6 | 22/22 · 18/22 | 0 |
| quote-pod-failure | без metrics | S1 | checkout | 0/1 | 1/1 | — | 0 | 0 | 1.0 | — | 0 |
| quote-pod-failure | без metrics | S4 | quote | 1/1 | 1/1 | 0/1 | 1003 | 1 | 3.9 | 7/7 · 0/7 | 0 |
| quote-pod-failure | без metrics | S5 | quote | 1/1 | 1/1 | 0/1 | 76397 | 12 | 32.8 | 18/18 · 15/18 | 0 |
| quote-pod-failure | без traces | S1 | checkout | 0/1 | 1/1 | — | 0 | 0 | 1.1 | — | 0 |
| quote-pod-failure | без traces | S4 | quote | 1/1 | 1/1 | 0/1 | 993 | 1 | 4.2 | 7/7 · 0/7 | 0 |
| quote-pod-failure | без traces | S5 | quote | 1/1 | 1/1 | 0/1 | 70903 | 12 | 30.2 | 16/16 · 11/16 | 0 |
| quote-pod-failure | без traces; граф: static | S1 | frontend | 0/1 | 0/1 | — | 0 | 0 | 0.0 | — | 0 |
| quote-pod-failure | без traces; граф: static | S4 | quote | 1/1 | 1/1 | 0/1 | 1233 | 1 | 6.1 | 7/7 · 0/7 | 0 |
| quote-pod-failure | без traces; граф: static | S5 | quote | 1/1 | 1/1 | 0/1 | 69949 | 12 | 31.8 | 20/20 · 13/20 | 0 |
| shipping-bad-config | обычные | S1 | shipping | 1/1 | 1/1 | — | 0 | 0 | 1.4 | — | 0 |
| shipping-bad-config | обычные | S2 | shipping | 1/1 | 1/1 | 0/1 | 7596 | 1 | 7.7 | 22/22 · 15/22 | 0 |
| shipping-bad-config | обычные | S3 | shipping | 1/1 | 1/1 | 1/1 | 1724 | 1 | 4.5 | 21/21 · 21/21 | 0 |
| shipping-bad-config | обычные | S4 | shipping | 1/1 | 1/1 | 0/1 | 2224 | 1 | 4.4 | 33/33 · 33/33 | 0 |
| shipping-bad-config | обычные | S5 | shipping | 1/1 | 1/1 | 1/1 | 31704 | 5 | 19.9 | 37/37 · 30/37 | 0 |
| shipping-bad-config | обычные | S6 | checkout | 0/1 | 1/1 | 0/1 | 77658 | 6 | 31.6 | 18/18 · 18/18 | 0 |
| shipping-bad-config | без logs | S1 | shipping | 1/1 | 1/1 | — | 0 | 0 | 0.6 | — | 0 |
| shipping-bad-config | без logs | S4 | shipping | 1/1 | 1/1 | 1/1 | 2204 | 1 | 5.3 | 42/42 · 38/42 | 0 |
| shipping-bad-config | без logs | S5 | shipping | 1/1 | 1/1 | 1/1 | 48260 | 7 | 20.2 | 25/25 · 18/25 | 0 |
| shipping-bad-config | без metrics | S1 | shipping | 1/1 | 1/1 | — | 0 | 0 | 1.0 | — | 0 |
| shipping-bad-config | без metrics | S4 | shipping | 1/1 | 1/1 | 1/1 | 1104 | 1 | 5.3 | 23/23 · 21/23 | 0 |
| shipping-bad-config | без metrics | S5 | shipping | 1/1 | 1/1 | 1/1 | 82194 | 12 | 32.8 | 25/27 · 19/27 | 0 |
| shipping-bad-config | без traces | S1 | shipping | 1/1 | 1/1 | — | 0 | 0 | 0.9 | — | 0 |
| shipping-bad-config | без traces | S4 | shipping | 1/1 | 1/1 | 1/1 | 1094 | 1 | 6.3 | 23/23 · 21/23 | 0 |
| shipping-bad-config | без traces | S5 | shipping | 1/1 | 1/1 | 1/1 | 28518 | 6 | 13.9 | 25/25 · 16/25 | 0 |
| shipping-bad-config | без traces; граф: static | S1 | shipping | 1/1 | 1/1 | — | 0 | 0 | 0.1 | — | 0 |
| shipping-bad-config | без traces; граф: static | S4 | shipping | 1/1 | 1/1 | 1/1 | 1330 | 1 | 4.2 | 22/22 · 20/22 | 0 |
| shipping-bad-config | без traces; граф: static | S5 | shipping | 1/1 | 1/1 | 1/1 | 36606 | 7 | 16.3 | 15/15 · 11/15 | 0 |
