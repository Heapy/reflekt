# Reflekt for IntelliJ IDEA

Build against a local IntelliJ installation with JDK 21 or later.

```sh
IDEA_HOME="$HOME/Applications/IntelliJ IDEA.app/Contents" ide/build.sh
```

Install `ide/build/Reflekt.zip` using **Settings → Plugins → Install Plugin from Disk**. Enable `ReflectionMode.REPORT` in the consumer. From the consumer project root run the following command with the path to this checkout.

```sh
python3 /path/to/reflekt/ide/report.py :app:compileKotlin
```

The script reruns the requested Gradle tasks and replaces `build/reports/reflekt.tsv` after a successful compilation. Pass all target compilation tasks in one invocation. Refresh the IDE project files to load the report. Warnings mark unsupported calls. Weak warnings mark lookups that may use a fallback. Editing a source file invalidates its highlights until the next report.
