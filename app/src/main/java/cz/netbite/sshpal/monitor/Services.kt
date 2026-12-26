package cz.netbite.sshpal.monitor

import androidx.annotation.StringRes
import cz.netbite.sshpal.R
import cz.netbite.sshpal.term.shellQuote

/** What starts and watches services on a server. */
enum class Manager { Systemd, OpenRc, None }

/** What a service is for, in a word a person knows. */
enum class Purpose(@StringRes val label: Int) {
    Web(R.string.service_web), Php(R.string.service_php), Database(R.string.service_database), Cache(R.string.service_cache), Search(R.string.service_search), Queue(R.string.service_queue),
    Mail(R.string.service_mail), Containers(R.string.service_containers), Names(R.string.service_names), Files(R.string.service_files), Vpn(R.string.service_vpn), Game(R.string.service_game),
    NodeApp(R.string.service_node), PythonApp(R.string.service_python), Own(R.string.service_own),
    Ssh(R.string.service_ssh), Firewall(R.string.service_firewall), Guard(R.string.service_guard), Backup(R.string.service_backup), Certificates(R.string.service_certificates),
    Cron(R.string.service_cron), Time(R.string.service_time), Updates(R.string.service_updates),
}

/** A service of this server that probably matters to somebody. [names] are all it goes by. */
data class Found(val unit: String, val purpose: Purpose, val names: Set<String> = setOf(unit))

data class ServiceState(
    val unit: String, val active: String, val sub: String,
    val installed: Boolean = true,
    val type: String = "",
    /** Whether it starts by itself: enabled, disabled, static, masked… */
    val start: String = "enabled",
    /** A socket, a timer or a path starts it when it is needed. */
    val onDemand: Boolean = false,
    /** It was to start, but what it asks for is not there, for example a file. */
    val notNeeded: Boolean = false,
) {
    enum class Rest { Waits, Done, Off, NotNeeded }

    /** Why it may be still without anything being wrong; null when it runs, or should. */
    val rest: Rest? get() = when {
        !installed || active != "inactive" -> null
        onDemand -> Rest.Waits
        start == "disabled" || start == "masked" -> Rest.Off
        type == "oneshot" -> Rest.Done
        notNeeded -> Rest.NotNeeded
        else -> null
    }

    /** One that fails and is started again and again calls itself "activating". */
    val ok: Boolean get() = rest != null || active in RUNS && sub != "auto-restart"

    private companion object {
        val RUNS = setOf("active", "activating", "reloading", "refreshing", "deactivating")
    }
}

/** Recognises what matters among a server's services, and reads their state. Reads only. */
object Services {
    private const val MOST = 40

    /** systemd allows no others; what comes from a server ends up in commands. */
    private val NAME = Regex("[A-Za-z0-9:_.\\\\@-]{1,200}")

    /**
     * What is switched on, runs or has failed, and what the timers start. The program is told by its path only: its
     * arguments may hold passwords.
     */
    fun script(): String = $$"""
        export LC_ALL=C; set -f
        if command -v systemctl >/dev/null 2>&1 && systemctl list-unit-files --type=service --no-legend --no-pager 2>/dev/null | grep -q .; then
          echo '## systemd'
          l='--plain --no-legend --no-pager'
          units=$({
            systemctl list-unit-files --type=service --state=enabled,enabled-runtime $l
            systemctl list-units --type=service --state=active,activating,failed $l
            timers=$(systemctl list-units --type=timer --all $l | awk '{ print $1 }')
            [ -n "$timers" ] && systemctl show -p Unit -- $timers | sed -n 's/^Unit=//p'
          } 2>/dev/null | awk '{ print $1 }' | grep '\.service$' | grep -v '@\.service$' | sort -u | head -n 400)
          [ -n "$units" ] && systemctl show -p Id -p Names -p Type -p LoadState -p FragmentPath -p ExecStart -- $units 2>/dev/null | sed 's/ ; argv\[\]=.*//'
        elif command -v rc-status >/dev/null 2>&1; then
          echo '## openrc'; rc-status -a 2>/dev/null
        else echo '## none'; fi
        exit 0
    """.trimIndent()

    /** Null when this is no answer at all. The most useful first. */
    fun parse(output: String): List<Found>? {
        val lines = output.lines()
        val all = when (lines.firstOrNull()) {
            "## systemd" -> blocks(lines.drop(1), "Id").mapNotNull(::recognise)
            "## openrc" -> openRc(lines.drop(1)).filter { it.start == "enabled" || it.active != "inactive" }.mapNotNull { s -> purposeOf(s.unit)?.let { Found(s.unit, it) } }
            "## none" -> emptyList()
            else -> return null
        }
        return all.distinctBy { it.unit }.sortedWith(compareBy({ it.purpose }, { it.unit })).take(MOST)
    }

    /** `Key=value` lines; an empty line ends one unit. */
    private fun blocks(lines: List<String>, needs: String): List<Map<String, String>> {
        val all = mutableListOf<MutableMap<String, String>>(LinkedHashMap())
        for (line in lines) {
            if (line.isBlank()) all += LinkedHashMap() else if ('=' in line) all.last().putIfAbsent(line.substringBefore('='), line.substringAfter('='))
        }
        return all.filter { needs in it }
    }

    private fun recognise(v: Map<String, String>): Found? {
        val unit = v["Id"].orEmpty().removeSuffix(".service")
        if (!NAME.matches(unit) || v["LoadState"].let { it != "loaded" }) return null
        val names = v["Names"].orEmpty().split(' ').map { it.removeSuffix(".service") }.filter { it.isNotEmpty() }.toSet() + unit
        val once = v["Type"] == "oneshot"
        val known = names.firstNotNullOfOrNull(::purposeOf)
        // A oneshot called after a server only gathers others or prepares something.
        if (known != null) return Found(unit, known, names).takeIf { !once || known in ONCE }
        // Put there by a person or an installer, not by the system's packages.
        if (once || !v["FragmentPath"].orEmpty().startsWith("/etc/systemd/system/") || unit.startsWith("snap.")) return null
        val program = v["ExecStart"].orEmpty().substringAfter("path=", "").substringBefore(' ').substringAfterLast('/')
        return Found(
            unit,
            when {
                NODE.matches(program) -> Purpose.NodeApp
                PYTHON.matches(program) -> Purpose.PythonApp
                else -> Purpose.Own
            },
            names,
        )
    }

    private val ONCE = setOf(Purpose.Firewall, Purpose.Backup, Purpose.Certificates, Purpose.Vpn)
    private val NODE = Regex("node(js)?|npm|npx|yarn|pnpm|bun|deno|pm2")
    private val PYTHON = Regex("python[0-9.]*|gunicorn|uvicorn|uwsgi|celery|hypercorn")

    /** Names differ between systems and versions, so each is a pattern; the part behind "@" is an instance. */
    private val KNOWN: List<Pair<Purpose, Regex>> = listOf(
        Purpose.Web to "nginx|apache2?|httpd|caddy|lighttpd|lsws|lshttpd|openlitespeed|litespeed|haproxy|traefik|varnish|angie|tomcat[0-9]*|envoy",
        Purpose.Php to "(rh-|alt-)?php[0-9.-]*-?(php-)?fpm[0-9.]*",
        Purpose.Database to "mysqld?|mariadbd?|postgresql(-[0-9.]+)?|postgres|mongod|mongodb|influxd(b)?|clickhouse-server|couchdb|cassandra|neo4j|cockroach(db)?|mssql-server|questdb",
        Purpose.Cache to "redis([-_]server|[-_]?[0-9]+)?|valkey([-_]server)?|keydb([-_]server)?|memcached|dragonfly",
        Purpose.Search to "elasticsearch|opensearch|meilisearch|typesense([-_]server)?|solr|manticore|sphinxsearch|searchd",
        Purpose.Queue to "rabbitmq([-_]server)?|mosquitto|nats([-_]server)?|kafka|beanstalkd|emqx",
        Purpose.Mail to "postfix|exim4?|dovecot|sendmail|opensmtpd|rspamd|opendkim|spamassassin|spamd|stalwart(-mail)?|cyrus-imapd",
        Purpose.Containers to "docker|podman|k3s(-agent)?|k0scontroller|kubelet|incus|lxd|libvirtd|nomad",
        Purpose.Names to "named|bind9?|unbound|dnsmasq|pdns(-recursor)?|coredns|knot|pihole-ftl|adguardhome",
        Purpose.Files to "smbd|samba|nfs-server|nfs-kernel-server|vsftpd|proftpd|pure-ftpd|minio|syncthing|seafile",
        Purpose.Vpn to "wg-quick|openvpn(-server|-client)?|tailscaled|headscale|zerotier-one|strongswan(-starter)?|ocserv|xray|v2ray|sing-box",
        Purpose.Game to "(.*[-_])?(minecraft|bedrock|papermc|valheim|factorio|terraria|palworld|satisfactory|rustserver|csgo|cs2|gmod|teamspeak3?|ts3server|zomboid|7dtd|enshrouded|arkserver|pterodactyl|wings|pufferpanel)([-_].*)?",
        Purpose.Ssh to "sshd?|dropbear",
        Purpose.Firewall to "ufw|firewalld|nftables|iptables|netfilter-persistent|shorewall|csf",
        Purpose.Guard to "fail2ban|crowdsec|sshguard|denyhosts",
        Purpose.Certificates to "(snap\\.)?certbot(\\.renew|-renew)?|acme(\\.sh)?|lego(-renew)?|dehydrated",
        Purpose.Cron to "crond?|cronie|fcron|dcron",
        Purpose.Time to "chronyd?|systemd-timesyncd|ntpd?|ntpsec|openntpd",
        Purpose.Updates to "unattended-upgrades|dnf-automatic(-install)?|yum-cron",
        Purpose.Backup to "(.*[-_.])?(backups?|borg(matic|backup)?|restic|rsnapshot|duplicity|duplicati|kopia|bacula-fd|bareos-fd|urbackup.*)([-_.].*)?",
    ).map { (purpose, names) -> purpose to Regex(names, RegexOption.IGNORE_CASE) }

    /** Of the package system, not of anybody's data. */
    private val NOT_BACKUP = setOf("dpkg-db-backup", "rpmdb-backup", "alpm-db-backup")

    fun purposeOf(unit: String): Purpose? = unit.substringBefore('@').let { name -> if (name in NOT_BACKUP) null else KNOWN.firstOrNull { it.second.matches(name) }?.first }

    // --- states, with every reading of the machine --------------------------------------------------

    /** For [Machine.script]. */
    fun states(units: List<String>): String = buildString {
        append("if command -v systemctl >/dev/null 2>&1; then echo '## services'\n")
        units.forEach {
            append("echo unit ${shellQuote(it)}; systemctl show -p ActiveState -p SubState -p LoadState -p Type -p UnitFileState -p TriggeredBy -p ConditionResult -p ConditionTimestampMonotonic -- ${shellQuote(it)} 2>/dev/null\n")
        }
        append("elif command -v rc-status >/dev/null 2>&1; then echo '## openrc'; echo 'asked${units.filter(NAME::matches).joinToString("") { " $it" }}'; rc-status -a 2>/dev/null; fi\n")
    }

    fun parseStates(lines: List<String>): List<ServiceState> {
        val all = mutableListOf<Pair<String, MutableMap<String, String>>>()
        for (line in lines) if (line.startsWith("unit ")) all += line.drop(5) to HashMap() else all.lastOrNull()?.second?.putIfAbsent(line.substringBefore('='), line.substringAfter('=', ""))
        return all.filter { "ActiveState" in it.second }.map { (unit, v) ->
            ServiceState(
                unit, v["ActiveState"].orEmpty(), v["SubState"].orEmpty(),
                installed = v["LoadState"] != "not-found",
                type = v["Type"].orEmpty(), start = v["UnitFileState"].orEmpty(), onDemand = !v["TriggeredBy"].isNullOrBlank(),
                // Never asked is not the same as asked and refused: then nobody has tried to start it since the server did.
                notNeeded = v["ConditionResult"] == "no" && (v["ConditionTimestampMonotonic"]?.toLongOrNull() ?: 0) > 0,
            )
        }
    }

    fun parseOpenRc(lines: List<String>): List<ServiceState> {
        val asked = lines.firstOrNull()?.takeIf { it.startsWith("asked") }?.split(' ')?.drop(1).orEmpty()
        val known = openRc(lines.drop(1)).associateBy { it.unit }
        return asked.map { known[it] ?: ServiceState(it, "inactive", "stopped", start = "disabled") }
    }

    private val RC_LINE = Regex("""\s*(\S+)\s+\[\s*(\w+).*]\s*""")

    /** ` nginx   [  started  ]` under `Runlevel: default`; what stands in a runlevel starts with the server. */
    private fun openRc(lines: List<String>): List<ServiceState> {
        var fixed = false
        val all = LinkedHashMap<String, ServiceState>()
        for (line in lines) {
            if (line.trim().startsWith("Runlevel:")) fixed = line.substringAfter(':').trim() in setOf("default", "boot", "sysinit")
            else if (line.trim().startsWith("Dynamic Runlevel:")) fixed = false
            else RC_LINE.matchEntire(line)?.destructured?.let { (name, state) ->
                val active = when (state) { "started", "starting", "inactive", "scheduled" -> "active"; "crashed" -> "failed"; else -> "inactive" }
                if (NAME.matches(name)) all.putIfAbsent(name, ServiceState(name, active, state, start = if (fixed) "enabled" else "disabled"))
            }
        }
        return all.values.toList()
    }

    fun same(a: String, b: String) = a.removeSuffix(".service") == b.removeSuffix(".service")
}
