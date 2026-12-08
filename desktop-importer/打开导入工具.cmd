@echo off
setlocal
set "PYTHONUTF8=1"
py -3 -B -c "import sys; sys.exit(sys.version_info < (3, 9))" >nul 2>nul
if not errorlevel 1 (
    py -3 -B "%~dp0weflow_importer.py" gui
    goto done
)
python -B -c "import sys; sys.exit(sys.version_info < (3, 9))" >nul 2>nul
if not errorlevel 1 (
    python -B "%~dp0weflow_importer.py" gui
    goto done
)
echo Python 3.9 or newer is required.
:done
if errorlevel 1 pause
