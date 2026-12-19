package local.wearable.tracker

import android.app.Activity
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView

class PrivacyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val inset = (resources.displayMetrics.density * 32).toInt()
        setContentView(ScrollView(this).apply {
            addView(TextView(context).apply {
                setPadding(inset, inset * 2, inset, inset * 2)
                textSize = 18f
                text = """Данные «Ритма»

По вашему запросу «Ритм» читает сон, пульс для расчёта нагрузки, пульс покоя, вариабельность пульса, шаги, дистанцию, расход энергии, вес, долю жира, частоту дыхания, SpO₂, VO₂ max, объём воды, активную энергию, набор высоты, рост, безжировую массу и тренировки без маршрутов за последние 29 дней из Health Connect. Выберите нужные разрешения в Android. Результаты попадают в историю и сводку на этом телефоне.

Для расчёта нагрузки сохраняются сводки пульса по минутам. Виджеты могут показывать сон, шаги, нагрузку и восстановление. Скрыть показатели можно в настройках главного экрана. PDF сохраняется только по вашему запросу без пароля.

Приложение хранит записи локально и включает их в защищённую паролем копию, когда вы сами создаёте её. Разрешения можно отозвать в Health Connect. Для удаления сохранённых записей откройте «Настройки» → «Источники данных» в «Ритме»."""
            })
        })
    }
}
