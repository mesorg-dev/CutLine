# Cutline Desktop (Windows)

Нативный десктопный видеоредактор Cutline для Windows на стеке **Rust + egui (eframe) + wgpu**.
Совместим с проектами `.cutline.json` и каталогом WGSL-шейдеров (`effects-catalog/`) из Android-версии Cutline.

## Запуск

1. Скачайте релизный архив `cutline-windows-x64.zip` из GitHub Actions (артефакт `cutline-windows-x64`) или соберите локально:
   ```powershell
   cargo build --release -p cutline-desktop
   ```
2. Для декодирования видео, генерации прокси и экспорта установите **FFmpeg** (`ffmpeg.exe` и `ffprobe.exe`):
   - Либо положите `ffmpeg.exe` и `ffprobe.exe` в папку `./ffmpeg/` рядом с `cutline-desktop.exe`,
   - Либо добавьте FFmpeg в системный `PATH`,
   - Либо укажите папку с FFmpeg прямо в шапке редактора через кнопку **«Указать папку FFmpeg»**.
3. Данные приложения, проекты, кэш прокси, скачанные эффекты и логи падений (`logs/crash_latest.txt`) хранятся в `%APPDATA%\Cutline\`.

## Горячие клавиши

| Клавиша | Действие |
|---|---|
| `Space` | Play / Пауза |
| `Left` / `Right` | Шаг на ±1 кадр |
| `Shift + Left` / `Shift + Right` | Шаг на ±10 кадров |
| `S` или `Ctrl + K` | Разрезать клип по Playhead |
| `Delete` | Удалить выделенный клип |
| `Ctrl + Z` / `Ctrl + Y` | Undo / Redo |
| `Ctrl + S` | Сохранить проект (`.cutline.json`) |
| `I` / `O` | Установить точку In / Out в нарезке (Slicer) |
| `Ctrl + Колесо мыши` | Масштабирование таймлайна |
