# Локальное обучение и сверка

Из каталога mobile с Python 3.11 и JDK 17 выполните команды в отдельном окружении. В ZIP нужны physiological_cycles.csv и workouts.csv с исходными заголовками WHOOP. Скрипты привязаны к историческому эксперименту. Для другого периода заранее задайте даты FOLDS и CUT в ritm_benchmark.py так, чтобы оставались полные периоды для обучения, валидации и независимой проверки. При недостаточной истории используйте обычную сборку.

```bash
umask 077
archive=/absolute/path/to/export.zip
mkdir -p build/private
python3.11 -m venv build/venv
source build/venv/bin/activate
python -m pip install -r research/requirements.txt
python research/ritm_benchmark.py "$archive" build/private
python research/export_models.py "$archive" build/private
(cd build/private && zip -q models.zip parameters.json test.csv)
python research/verify.py "$archive" build/private/models.zip
python lab/pack.py build/private/models.zip build/private/ModelData.java
bash build-app.sh
```

При наличии готового архива параметров можно перейти сразу к lab/pack.py. В нём нужен parameters.json. Для verify.py также нужен test.csv. Скрипт проверки воспроизводит расчёты на JVM и сравнивает их с сохранёнными прогнозами Python. Совпадение прогнозов проверяет перенос кода. Ошибку относительно оригинальных оценок показывает MAE. Длительность покрытия пульса и качество данных телефона проверяйте отдельно.

Данные, отчёты, параметры и готовый персональный APK оставляйте за пределами публичного репозитория.
