package kr.leejimin.localaiagent

import android.app.Application
import kr.leejimin.localaiagent.core.AgentEngine
import kr.leejimin.localaiagent.core.Gateway
import kr.leejimin.localaiagent.core.LlmCaller
import kr.leejimin.localaiagent.core.ModelCooldown
import kr.leejimin.localaiagent.core.ProjectRepository
import kr.leejimin.localaiagent.core.SkillRepository
import kr.leejimin.localaiagent.data.MemoryDb
import kr.leejimin.localaiagent.data.SqliteSkillStore
import kr.leejimin.localaiagent.platform.HttpUrlTransport
import kr.leejimin.localaiagent.platform.ModelCatalogService
import kr.leejimin.localaiagent.platform.Prefs
import kr.leejimin.localaiagent.platform.Speaker
import kr.leejimin.localaiagent.platform.UpdateManager
import kr.leejimin.localaiagent.platform.UsageTracker
import kr.leejimin.localaiagent.tools.AndroidToolBox

class AgentApplication : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var db: MemoryDb
        private set
    lateinit var tools: AndroidToolBox
        private set
    lateinit var usage: UsageTracker
        private set
    lateinit var updates: UpdateManager
        private set
    lateinit var skills: SkillRepository
        private set
    lateinit var projects: ProjectRepository
        private set
    lateinit var catalog: ModelCatalogService
        private set
    lateinit var speaker: Speaker
        private set

    /** Model cooldowns survive across conversations and bridge requests. */
    val cooldowns = ModelCooldown()

    val transport = HttpUrlTransport()
    val caller: LlmCaller by lazy { LlmCaller(transport, usage, cooldowns) }
    val gateway: Gateway by lazy { Gateway(transport, usage) }
    val engine: AgentEngine by lazy { AgentEngine(caller, tools) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        db = MemoryDb(this)
        usage = UsageTracker(this, prefs)
        updates = UpdateManager(this)
        skills = SkillRepository(SqliteSkillStore(db))
        projects = ProjectRepository(db)
        catalog = ModelCatalogService(this, prefs)
        tools = AndroidToolBox(
            context = this,
            db = db,
            disabledTools = { prefs.disabledTools },
            skillLookup = { name -> skills.byName(name) },
        )
        speaker = Speaker(this)
    }

    companion object {
        lateinit var instance: AgentApplication
            private set
    }
}
