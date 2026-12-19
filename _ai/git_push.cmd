@echo off
chcp 65001 >nul
cd /d "%~dp0.."
set LOG=_ai\git_push_log.txt
echo ===== %date% %time% ===== > %LOG%

rem --- 若还有 git 在跑，先等它结束 ---
:waitgit
tasklist /FI "IMAGENAME eq git.exe" 2>nul | find /I "git.exe" >nul
if not errorlevel 1 (
  echo 等待另一个 git 进程结束...
  timeout /t 3 >nul
  goto waitgit
)
rem --- 清理上次中断留下的锁 ---
if exist .git\index.lock del /f /q .git\index.lock && echo removed stale index.lock >> %LOG%

if not exist .git git init >> %LOG% 2>&1
git config user.name >nul 2>&1 || git config user.name "douyuzhi2924"
git config user.email >nul 2>&1 || git config user.email "douyuzhi2924@users.noreply.github.com"
git config core.autocrlf false
git config core.quotepath false

echo 正在添加文件（约 40 MB，请勿关闭窗口）...
git add -A >> %LOG% 2>&1
git commit -q -m "Initial commit: Mendix Agent Builder + Ollama + PgVector knowledge base pipeline" >> %LOG% 2>&1
git branch -M main >> %LOG% 2>&1
git remote get-url origin >nul 2>&1 || git remote add origin https://github.com/douyuzhi2924/Agents.git
echo ----- files ----- >> %LOG%
git ls-files | find /c /v "" >> %LOG%
git count-objects -vH >> %LOG% 2>&1
echo ----- push ----- >> %LOG%
echo 正在推送到 GitHub（首次会弹出登录授权）...
git push -u origin main >> %LOG% 2>&1
echo exit=%errorlevel% >> %LOG%
type %LOG%
pause
