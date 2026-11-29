// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 DiscMount contributors

package dev.discmount.app

internal object MobileStrings {
    private val rows = mapOf(
        "mobile_hint" to Pair("Connect a compatible USB optical drive, then tap Mount.", "Подключите совместимый USB-привод и нажмите «Подключить»."),
        "mobile_mount" to Pair("Mount", "Подключить"),
        "mobile_eject" to Pair("Eject", "Извлечь"),
        "mobile_menu" to Pair("More options", "Другие действия"),
        "mobile_detached" to Pair("USB drive disconnected or disc unavailable.", "USB-привод отсоединён или диск недоступен."),
        "mobile_up" to Pair("Up", "На уровень выше"),
        "mobile_select_all" to Pair("Select all", "Выбрать всё"),
        "mobile_clear" to Pair("Clear selection", "Снять выделение"),
        "mobile_copy_selected" to Pair("Copy selected", "Копировать выбранное"),
        "mobile_copy_disc" to Pair("Copy whole disc", "Копировать весь диск"),
        "mobile_select_entry" to Pair("Select %s", "Выделить %s"),
        "mobile_path" to Pair("Path  %s", "Путь  %s"),
        "mobile_cancel" to Pair("Cancel", "Отмена"),
        "mobile_verify" to Pair("Verify SHA-256", "Проверять SHA-256"),
        "mobile_size_mode" to Pair("Size verification", "Проверка размера"),
        "mobile_hash_mode" to Pair("SHA-256 verification", "Проверка SHA-256"),
        "mobile_pick_title" to Pair("Destination folder", "Целевая папка"),
        "mobile_pick" to Pair("Choose or create a folder such as Documents/DiscMount. Keep the app open while copying.", "Выберите или создайте папку, например Documents/DiscMount. Держите приложение открытым во время копирования."),
        "mobile_pick_button" to Pair("Choose folder", "Выбрать папку"),
        "mobile_pick_cancelled" to Pair("Folder selection cancelled.", "Выбор папки отменён."),
        "mobile_pick_error" to Pair("Could not open the system folder picker.", "Не удалось открыть системный выбор папки."),
        "mobile_scanning" to Pair("Scanning the disc…", "Сканирование диска…"),
        "mobile_cancelling" to Pair("Cancelling…", "Отмена…"),
        "mobile_writing" to Pair("Copying %s", "Копирование %s"),
        "mobile_checking" to Pair("Checking %s", "Проверка %s"),
        "mobile_progress" to Pair("%1$d/%2$d files processed · %3$s / %4$s", "Файлов обработано %1$d/%2$d · %3$s / %4$s"),
        "mobile_rate" to Pair("%s/s", "%s/с"),
        "mobile_eta" to Pair("about %d s left", "осталось около %d с"),
        "mobile_capacity" to Pair("The provider does not report available space.", "Провайдер не сообщает об остатке места."),
        "mobile_report" to Pair("Export report", "Отчёт о копировании"),
        "mobile_details" to Pair("Report", "Отчёт"),
        "mobile_totals" to Pair("Verified files %1$d · folders %2$d\nSkipped %3$d · errors %4$d\nVerified data %5$s", "Проверено файлов %1$d · папок %2$d\nПропущено %3$d · ошибок %4$d\nПроверено данных %5$s"),
        "mobile_cancelled" to Pair("Export cancelled.", "Копирование отменено."),
        "mobile_finished" to Pair("Export ended.", "Копирование завершено."),
        "mobile_partial" to Pair("Incomplete item remains at %s", "Неполный объект остался по пути %s"),
        "mobile_omitted" to Pair("Additional entries: %d", "Дополнительных записей: %d"),
        "mobile_collision" to Pair("Name conflict", "Конфликт имён"),
        "mobile_unsafe" to Pair("Unsafe disc entry", "Небезопасное имя на диске"),
        "mobile_source_changed" to Pair("The source disc or USB connection changed. Mount the disc again.", "Диск или USB-соединение изменились. Подключите диск заново."),
        "mobile_unsupported" to Pair("Export supports unencrypted data discs.", "Копирование поддерживает незашифрованные диски с данными."),
        "mobile_limit" to Pair("Disc tree exceeds the supported limits", "Превышены ограничения дерева диска"),
        "mobile_space" to Pair("Insufficient destination space (available / required bytes)", "Мало места в целевой папке (доступно / требуется байт)"),
        "mobile_size" to Pair("Unexpected file size or early end of data", "Неожиданный размер файла или преждевременный конец данных"),
        "mobile_hash" to Pair("SHA-256 mismatch", "SHA-256 не совпадает"),
        "mobile_readback" to Pair("Could not reread the destination", "Не удалось перечитать файл назначения"),
        "mobile_io" to Pair("Read or write failed", "Ошибка чтения или записи"),
        "mobile_close" to Pair("Close", "Закрыть"),
    )

    fun get(key: String, language: Lang): String? = rows[key]?.let { if (language == Lang.RU) it.second else it.first }
}
