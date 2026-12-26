package cz.netbite.sshpal

import cz.netbite.sshpal.monitor.Found
import cz.netbite.sshpal.monitor.Level
import cz.netbite.sshpal.monitor.Machine
import cz.netbite.sshpal.monitor.Manager
import cz.netbite.sshpal.monitor.MonitorState
import cz.netbite.sshpal.monitor.Purpose
import cz.netbite.sshpal.monitor.ServiceState
import cz.netbite.sshpal.monitor.Services
import cz.netbite.sshpal.monitor.problemsOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ServicesTest {
    private fun run(script: String, path: String = "/usr/bin:/bin"): String {
        val p = ProcessBuilder("/bin/sh", "-s").redirectErrorStream(true).apply { environment()["PATH"] = path }.start()
        p.outputStream.use { it.write("{\n$script\n} </dev/null 2>&1\n".toByteArray()) }
        val out = p.inputStream.bufferedReader().readText().trimEnd('\n')
        assertTrue(p.waitFor(60, TimeUnit.SECONDS))
        return out
    }

    private val systemd get() = File("/run/systemd/system").isDirectory

    @Test fun recognisesWhatMattersOnThisMachine() {
        assumeTrue(systemd)
        val out = run(Services.script())
        assertFalse("arguments can hold passwords and stay on the server", "argv" in out)
        val found = Services.parse(out)!!
        println("FOUND here: " + found.groupingBy { it.purpose }.eachCount())
        assertTrue(found.isNotEmpty())
        val names = found.map { it.unit }
        for (plumbing in listOf("dbus", "getty@tty1", "systemd-journald", "systemd-logind", "polkit", "dpkg-db-backup", "logrotate", "user@0")) assertFalse(plumbing, plumbing in names)
        val states = Machine.parse(run(Machine.script(names)))!!.services
        assertEquals("every one of them has a state", names, states.map { it.unit })
        assertTrue(states.all { it.installed })
    }

    private fun unit(id: String, type: String = "simple", path: String = "/usr/lib/systemd/system/$id.service", program: String = "/usr/sbin/$id", names: String = "$id.service", load: String = "loaded") =
        "Id=$id.service\nNames=$names\nLoadState=$load\nFragmentPath=$path\nType=$type\nExecStart={ path=$program\n"

    @Test fun namesDifferAndWhatSomebodyAddedCounts() {
        val own = "/etc/systemd/system"
        val out = "## systemd\n" + listOf(
            unit("mariadb", "notify", names = "mariadb.service mysql.service mysqld.service"), unit("php8.3-fpm", "notify"), unit("sshd"), unit("apache2", "notify"), unit("redis-server", "notify"),
            unit("postgresql", "oneshot", program = "/bin/true"), unit("postgresql@16-main", "forking"), unit("ufw", "oneshot"), unit("certbot", "oneshot"), unit("shop-backup", "oneshot", "$own/shop-backup.service"),
            unit("shop-api", path = "$own/shop-api.service", program = "/usr/bin/node"), unit("mailer", path = "$own/mailer.service", program = "/srv/mailer/venv/bin/python3"), unit("tool", path = "$own/tool.service", program = "/opt/tool/run"),
            unit("minecraft@survival", path = "$own/minecraft@.service", program = "/usr/bin/java"), unit("prepare", "oneshot", "$own/prepare.service"), unit("snap.lxd.daemon", path = "$own/snap.lxd.daemon.service"),
            unit("networkd-dispatcher", program = "/usr/bin/python3"), unit("dbus"), unit("dpkg-db-backup", "oneshot"), unit("nginx", load = "not-found"), unit("evil; reboot", path = "$own/x"),
        ).joinToString("\n")
        val found = Services.parse(out)!!
        assertEquals(
            mapOf(
                "apache2" to Purpose.Web, "php8.3-fpm" to Purpose.Php, "mariadb" to Purpose.Database, "postgresql@16-main" to Purpose.Database, "redis-server" to Purpose.Cache, "minecraft@survival" to Purpose.Game,
                "shop-api" to Purpose.NodeApp, "mailer" to Purpose.PythonApp, "tool" to Purpose.Own, "sshd" to Purpose.Ssh, "ufw" to Purpose.Firewall, "shop-backup" to Purpose.Backup, "certbot" to Purpose.Certificates,
            ),
            found.associate { it.unit to it.purpose },
        )
        assertTrue("known by its other name as well", "mysql" in found.first { it.unit == "mariadb" }.names)
        assertNull(Services.parse("sh: 1: Syntax error"))
        assertEquals(emptyList<Found>(), Services.parse("## none"))
    }

    /** The first seven are answers of a real systemd 259, only the names are changed; the last three follow its manual. */
    private val answers = """
        unit chrony
        TriggeredBy=
        LoadState=loaded
        ActiveState=active
        SubState=running
        UnitFileState=enabled
        ConditionResult=yes
        ConditionTimestampMonotonic=4426305918657
        Type=notify
        unit certbot
        TriggeredBy=certbot.timer
        LoadState=loaded
        ActiveState=inactive
        SubState=dead
        UnitFileState=static
        ConditionResult=yes
        ConditionTimestampMonotonic=4481834142145
        Type=oneshot
        unit e2scrub_reap
        TriggeredBy=
        LoadState=loaded
        ActiveState=inactive
        SubState=dead
        UnitFileState=enabled
        ConditionResult=yes
        ConditionTimestampMonotonic=5582249
        Type=oneshot
        unit rsync
        TriggeredBy=
        LoadState=loaded
        ActiveState=inactive
        SubState=dead
        UnitFileState=disabled
        ConditionResult=no
        ConditionTimestampMonotonic=0
        Type=simple
        unit agent
        TriggeredBy=
        LoadState=loaded
        ActiveState=inactive
        SubState=dead
        UnitFileState=enabled
        ConditionResult=no
        ConditionTimestampMonotonic=4781738
        Type=simple
        unit atd
        TriggeredBy=
        LoadState=loaded
        ActiveState=inactive
        SubState=dead
        UnitFileState=enabled
        ConditionResult=no
        ConditionTimestampMonotonic=0
        Type=simple
        unit nginx
        TriggeredBy=
        LoadState=not-found
        ActiveState=inactive
        SubState=dead
        UnitFileState=
        ConditionResult=no
        ConditionTimestampMonotonic=0
        Type=
        unit shop
        LoadState=loaded
        ActiveState=failed
        SubState=failed
        UnitFileState=disabled
        Type=simple
        unit looping
        LoadState=loaded
        ActiveState=activating
        SubState=auto-restart
        UnitFileState=enabled
        ConditionResult=yes
        Type=simple
        unit ssh
        TriggeredBy=ssh.socket
        LoadState=loaded
        ActiveState=inactive
        SubState=dead
        UnitFileState=disabled
        Type=notify
    """.trimIndent().lines()

    @Test fun onlyWhatIsWrongIsAProblem() {
        val states = Services.parseStates(answers)
        assertEquals(
            mapOf(
                "chrony" to null, "certbot" to ServiceState.Rest.Waits, "e2scrub_reap" to ServiceState.Rest.Done, "rsync" to ServiceState.Rest.Off, "agent" to ServiceState.Rest.NotNeeded,
                "atd" to null, "nginx" to null, "shop" to null, "looping" to null, "ssh" to ServiceState.Rest.Waits,
            ),
            states.associate { it.unit to it.rest },
        )
        assertEquals("enabled and never started, missing, failed, starting again and again", listOf("atd", "nginx", "shop", "looping"), states.filter { !it.ok }.map { it.unit })
        val machine = Machine.parse("## load\n1 1 1 1/1 1\n")!!.copy(services = states, failedUnits = listOf("shop.service", "other.service"))
        val problems = problemsOf(androidx.test.core.app.ApplicationProvider.getApplicationContext(), MonitorState(machine))
        assertEquals("each once, also when systemd lists it as failed", listOf("atd", "nginx", "shop", "looping", "other.service"), problems.filter { it.level == Level.Bad }.map { it.title })
    }

    /** As OpenRC's rc-status prints it; no such system was at hand. */
    private val openRc = """
        Runlevel: default
         crond                                                             [  started  ]
         nginx                                                             [  crashed  ]
         postgresql                                                        [  started 5 day(s) 01:02:03 (0) ]
         sshd                                                              [  stopped  ]
         local                                                             [  started  ]
        Dynamic Runlevel: hotplugged
        Dynamic Runlevel: needed/wanted
         sysfs                                                             [  started  ]
        Dynamic Runlevel: manual
         redis                                                             [  stopped  ]
    """.trimIndent()

    private fun fake(name: String, answer: String): String {
        val dir = Files.createTempDirectory("sshpal-rc").toFile()
        for (tool in listOf("sh", "grep", "awk", "sed", "sort", "head", "cat", "uname", "tr", "ps", "cut", "sleep", "df", "tail")) run("ln -s \$(command -v $tool) '$dir/$tool'")
        if (name.isNotEmpty()) File(dir, name).apply { writeText("#!/bin/sh\ncat <<'X'\n$answer\nX\n"); setExecutable(true) }
        return dir.path
    }

    @Test fun openRcIsUnderstoodAndNeitherIsSaid() {
        val rc = fake("rc-status", openRc)
        val found = Services.parse(run(Services.script(), rc))!!
        assertEquals(listOf("nginx", "postgresql", "sshd", "crond"), found.map { it.unit })
        val m = Machine.parse(run(Machine.script(found.map { it.unit } + "redis"), rc))!!
        assertEquals(Manager.OpenRc, m.manager)
        assertEquals(mapOf("nginx" to false, "postgresql" to true, "sshd" to false, "crond" to true, "redis" to true), m.services.associate { it.unit to it.ok })
        val bare = fake("", "")
        assertEquals(emptyList<Found>(), Services.parse(run(Services.script(), bare)))
        assertEquals(Manager.None, Machine.parse(run(Machine.script(emptyList()), bare))!!.manager)
        File(rc).deleteRecursively(); File(bare).deleteRecursively()
    }
}
