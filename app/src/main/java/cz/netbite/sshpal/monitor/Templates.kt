package cz.netbite.sshpal.monitor

import androidx.annotation.StringRes
import cz.netbite.sshpal.R
import cz.netbite.sshpal.data.CheckEntity
import cz.netbite.sshpal.term.shellQuote

data class TemplateField(
    val key: String,
    @StringRes val label: Int,
    @StringRes val hint: Int,
    val required: Boolean = false,
    val default: String = "",
)

/** A ready check with blanks to fill in. Nothing in it knows a particular server. */
class Template(
    @StringRes val title: Int,
    @StringRes val about: Int,
    val fields: List<TemplateField>,
    /** Lists possible values of the first field, one per line. */
    val discover: String? = null,
    val build: (Map<String, String>) -> CheckEntity,
)

object Templates {

    private const val ROW = "row() { printf '%s\\t%s\\t%s\\n' \"\$1\" \"\$2\" \"\$3\"; }\nnow=\$(date +%s)"

    /** Root reads as the owner of the program, so that no file of a site ever becomes root's. */
    private val AS_OWNER = """
        cd /; as=''; owner=${'$'}(stat -Lc %U "${'$'}(command -v crm)" 2>/dev/null)
        [ "${'$'}(id -u)" = 0 ] && [ -n "${'$'}owner" ] && [ "${'$'}owner" != root ] && as="runuser -u ${'$'}owner --"
    """.trimIndent()

    private val ANSWERS = """
        set -- ${'$'}(curl -s -m 10 -o /dev/null -w '%{http_code} %{time_total}' "https://${'$'}host${'$'}path")
        code=${'$'}{1:-000}; ms=${'$'}(echo "${'$'}{2:-0}" | awk '{ printf "%d", ${'$'}1 * 1000 }')
        case ${'$'}code in
          000) row bad Answers 'no answer' ;;
          2*|3*) [ "${'$'}ms" -gt 2000 ] && row warn Answers "slow, ${'$'}ms ms" || row ok Answers "${'$'}ms ms" ;;
          *) row bad Answers "HTTP ${'$'}code" ;;
        esac
    """.trimIndent()

    private val CERTIFICATE = """
        end=${'$'}(echo | timeout 10 openssl s_client -servername "${'$'}host" -connect "${'$'}host:443" 2>/dev/null | openssl x509 -noout -enddate 2>/dev/null | cut -d= -f2)
        if [ -n "${'$'}end" ]; then
          days=${'$'}(( (${'$'}(date -d "${'$'}end" +%s) - now) / 86400 ))
          if [ "${'$'}days" -lt 7 ]; then row bad Certificate "${'$'}days days left"
          elif [ "${'$'}days" -lt 20 ]; then row warn Certificate "${'$'}days days left"
          else row ok Certificate "${'$'}days days left"; fi
        else row unknown Certificate 'could not read it'; fi
    """.trimIndent()

    private val BACKUP = """
        if [ -n "${'$'}backups" ]; then
          if ! ls "${'$'}backups" >/dev/null 2>&1; then row unknown Backup "cannot read ${'$'}backups"
          else
            newest=${'$'}(find "${'$'}backups" -type f -size +1k -printf '%T@\n' 2>/dev/null | sort -n | tail -n 1 | cut -d. -f1)
            if [ -z "${'$'}newest" ]; then row bad Backup 'none found'
            else
              hours=${'$'}(( (now - newest) / 3600 ))
              if [ "${'$'}hours" -ge 50 ]; then row bad Backup "${'$'}hours h old"
              elif [ "${'$'}hours" -ge 26 ]; then row warn Backup "${'$'}hours h old"
              else row ok Backup "${'$'}hours h old"; fi
            fi
          fi
        fi
    """.trimIndent()

    private val SITE = TemplateField("host", R.string.field_site, R.string.field_site_hint, required = true)
    private val BACKUPS = TemplateField("backups", R.string.field_backups, R.string.field_backups_hint)

    private fun assign(values: Map<String, String>, vararg keys: String) =
        keys.joinToString("\n") { "$it=${shellQuote(values[it].orEmpty().trim())}" }

    /** What a person pastes as an address, down to the bare host name. */
    fun hostOf(text: String) = text.trim().removePrefix("https://").removePrefix("http://").substringBefore('/')

    /** The one for whoever has a web server. */
    val website: Template get() = all.first { it.title == R.string.template_website }

    val all: List<Template> = listOf(
        Template(
            R.string.template_crm, R.string.template_crm_about,
            listOf(
                SITE,
                BACKUPS,
                TemplateField("errorlog", R.string.field_errorlog, R.string.field_errorlog_hint),
            ),
            discover = "crm fleet --hosts",
        ) { v ->
            val host = hostOf(v["host"].orEmpty())
            CheckEntity(
                workspaceId = 0, name = host, reader = Reader.List.name, everySeconds = 300,
                command = listOf(
                    assign(v + ("host" to host), "host", "backups", "errorlog"),
                    "path=/crm-api/ping", ROW, AS_OWNER, ANSWERS,
                    """
                    headers=${'$'}(curl -sI -m 10 "https://${'$'}host/" | tr -d '\r')
                    version=${'$'}(echo "${'$'}headers" | sed -n 's/^x-crm-version: *//Ip'); release=${'$'}(echo "${'$'}headers" | sed -n 's/^x-crm-release: *//Ip' | cut -c1-8)
                    [ -n "${'$'}version" ] && row info Release "${'$'}version (${'$'}release)" || row info Release 'not shown by the site'
                    jobs=${'$'}(timeout 25 ${'$'}as crm --host="${'$'}host" cron:status 2>&1); code=${'$'}?
                    summary=${'$'}(echo "${'$'}jobs" | grep -E '^(Success|Error)' | tail -n 1 | sed -e 's/^[A-Za-z]*: *//' -e 's/^cron:status[^a-z]*//' | cut -c1-160)
                    case ${'$'}code in
                      0) row ok Scheduler "${'$'}{summary:-running}" ;;
                      1) row bad Scheduler "${'$'}{summary:-jobs are late or missing}" ;;
                      *) row unknown Scheduler "${'$'}(echo "${'$'}jobs" | tail -n 1 | cut -c1-160)" ;;
                    esac
                    """.trimIndent(),
                    BACKUP, CERTIFICATE,
                    """
                    if [ -n "${'$'}errorlog" ]; then
                      if [ ! -r "${'$'}errorlog" ]; then row unknown Fatals "cannot read ${'$'}errorlog"
                      else
                        since=${'$'}((now - 86400))
                        last=${'$'}(tail -n 5000 "${'$'}errorlog" | grep -E 'PHP (Fatal|Parse) error|Uncaught|dispatch fatal|boot failed' | tail -n 1)
                        at=${'$'}(date -d "${'$'}(echo "${'$'}last" | sed -n 's/^\[\([^]]*\)\].*/\1/p' | sed 's/\.[0-9]*//')" +%s 2>/dev/null || echo 0)
                        if [ -n "${'$'}last" ] && [ "${'$'}at" -ge "${'$'}since" ]; then row bad Fatals "${'$'}(( (now - at) / 60 )) min ago: ${'$'}(echo "${'$'}last" | grep -oE '(PHP (Fatal|Parse)|Uncaught|dispatch fatal|boot failed).*' | cut -c1-140)"
                        else row ok Fatals 'none in 24 h'; fi
                      fi
                    fi
                    """.trimIndent(),
                ).joinToString("\n"),
            )
        },
        Template(
            R.string.template_website, R.string.template_website_about, listOf(SITE, BACKUPS),
        ) { v ->
            val host = hostOf(v["host"].orEmpty())
            CheckEntity(
                workspaceId = 0, name = host, reader = Reader.List.name, everySeconds = 300,
                command = listOf(assign(v + ("host" to host), "host", "backups"), "path=/", ROW, ANSWERS, BACKUP, CERTIFICATE).joinToString("\n"),
            )
        },
        Template(
            R.string.template_engine, R.string.template_engine_about,
            listOf(
                TemplateField("url", R.string.field_engine_url, R.string.field_engine_url_hint, required = true),
                TemplateField("unit", R.string.field_unit, R.string.field_unit_hint),
            ),
        ) { v ->
            CheckEntity(
                workspaceId = 0, name = "AI engine", reader = Reader.List.name, everySeconds = 60,
                command = listOf(
                    assign(v, "url", "unit"), ROW,
                    """
                    if [ -n "${'$'}unit" ]; then
                      state=${'$'}(systemctl is-active "${'$'}unit" 2>/dev/null)
                      [ "${'$'}state" = active ] && row ok Service running || row bad Service "${'$'}{state:-unknown}"
                    fi
                    answer=${'$'}(curl -s -m 10 "${'$'}url")
                    case ${'$'}answer in
                      *'"ok":true'*'"draining":true'*) row warn Answers 'finishing work before a restart' ;;
                      *'"ok":true'*) row ok Answers healthy ;;
                      '') row bad Answers 'no answer' ;;
                      *) row bad Answers "${'$'}(echo "${'$'}answer" | head -n 1 | cut -c1-120)" ;;
                    esac
                    """.trimIndent(),
                ).joinToString("\n"),
            )
        },
        Template(
            R.string.template_php, R.string.template_php_about,
            listOf(SITE, TemplateField("phplog", R.string.field_phplog, R.string.field_phplog_hint)), discover = "crm fleet --hosts",
        ) { v ->
            CheckEntity(
                workspaceId = 0, name = "PHP", reader = Reader.List.name, everySeconds = 120,
                command = listOf(
                    assign(v + ("host" to hostOf(v["host"].orEmpty())), "host", "phplog"), ROW, AS_OWNER,
                    """
                    answer=${'$'}(timeout 25 ${'$'}as crm --host="${'$'}host" opcache 2>&1 | grep '^opcache=' | head -n 1)
                    text=${'$'}(echo "${'$'}answer" | sed 's/^opcache=[^ ]* *//' | cut -c1-240)
                    case ${'$'}answer in
                      opcache=ok*) row ok OPcache "${'$'}text" ;;
                      opcache=*) row warn OPcache "${'$'}(echo "${'$'}answer" | sed 's/^opcache=//' | cut -c1-240)" ;;
                      *) row unknown OPcache 'no answer from crm opcache' ;;
                    esac
                    set -- ${'$'}(ps -eo state=,args= | awk '/php-fpm: pool/ && !/awk/ { all++; if (${'$'}1 == "R" || ${'$'}1 == "D") busy++ } END { print all+0, busy+0 }')
                    row info Workers "${'$'}2 of ${'$'}1 busy"
                    if [ -n "${'$'}phplog" ]; then
                      if [ ! -r "${'$'}phplog" ]; then row unknown 'Worker limit' "cannot read ${'$'}phplog"
                      else
                        hits=${'$'}(grep -F "[${'$'}(LC_ALL=C date +%d-%b-%Y)" "${'$'}phplog" | grep -c 'max_children')
                        [ "${'$'}hits" -gt 0 ] && row warn 'Worker limit' "reached ${'$'}hits times today" || row ok 'Worker limit' 'not reached today'
                      fi
                    fi
                    """.trimIndent(),
                ).joinToString("\n"),
            )
        },
        Template(R.string.template_linux, R.string.template_linux_about, listOf(BACKUPS)) { v ->
            CheckEntity(
                workspaceId = 0, name = "Linux", reader = Reader.List.name, everySeconds = 300,
                command = listOf(
                    assign(v, "backups"), ROW,
                    """
                    [ -f /var/run/reboot-required ] && row warn Restart 'needed to finish updates' || row ok Restart 'not needed'
                    inodes=${'$'}(df -P -i -x tmpfs -x devtmpfs -x squashfs -x overlay 2>/dev/null | awk 'NR>1 && ${'$'}5+0 > m { m = ${'$'}5+0 } END { print m+0 }')
                    [ "${'$'}inodes" -ge 90 ] && row bad 'File count' "${'$'}inodes % of the limit" || row ok 'File count' "${'$'}inodes % of the limit"
                    if command -v timedatectl >/dev/null 2>&1; then
                      [ "${'$'}(timedatectl show -p NTPSynchronized --value 2>/dev/null)" = yes ] && row ok Clock synchronized || row warn Clock 'not synchronized'
                    fi
                    readonly=${'$'}(awk '${'$'}1 ~ /^\/dev\// && ${'$'}3 !~ /squashfs|iso9660/ && ${'$'}4 ~ /^ro(,|${'$'})/ { print ${'$'}2 }' /proc/mounts | head -n 1)
                    [ -n "${'$'}readonly" ] && row bad Disks "${'$'}readonly is read-only" || row ok Disks writable
                    """.trimIndent(),
                    BACKUP,
                ).joinToString("\n"),
            )
        },
    )
}
