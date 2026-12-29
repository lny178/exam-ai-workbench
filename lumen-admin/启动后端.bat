@echo off
cd /d "D:\personnalengineer\ai-code-helper\airuoyisystem\ruoyi-ai-main\lumen-admin"
REM 使用本机 JDK 21（E:\jdk\jdk-21.0.13.1+2，已在 PATH 中）
java "@run.argfile" -Dfile.encoding=UTF-8 -Dsun.stdout.encoding=UTF-8 -Dsun.stderr.encoding=UTF-8 com.lumen.LumenApplication > run.log 2> run.err.log
