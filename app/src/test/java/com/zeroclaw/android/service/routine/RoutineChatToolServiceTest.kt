/*
 * Copyright 2026 Zero-Assist Community
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.zeroclaw.android.service.routine

import com.zeroclaw.android.data.local.dao.FakeRoutineDao
import com.zeroclaw.android.data.local.dao.FakeRoutineProposalDao
import com.zeroclaw.android.data.repository.RoutineProposalRepository
import com.zeroclaw.android.data.repository.RoutineRepository
import com.zeroclaw.android.model.Agent
import com.zeroclaw.android.model.AgentRole
import com.zeroclaw.android.routine.Routine
import com.zeroclaw.android.routine.RoutineAction
import com.zeroclaw.android.routine.RoutineConstraints
import com.zeroclaw.android.routine.RoutineNotifyPolicy
import com.zeroclaw.android.routine.RoutineProposalAction
import com.zeroclaw.android.routine.RoutineProposalStatus
import com.zeroclaw.android.routine.RoutineTrigger
import com.zeroclaw.android.ui.screen.settings.TestSettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.ZoneOffset

@DisplayName("RoutineChatToolService")
class RoutineChatToolServiceTest {
    private val zone = ZoneOffset.UTC
    private val now = 1_000L

    @Test
    @DisplayName("create persists a pending proposal with defaults and does not save a routine")
    fun `create persists pending proposal without saving routine`() = runTest {
        val harness = harness()

        val response =
            harness.service.handle(
                """{"action":"create","name":"Drink water","time_of_day":"11pm","prompt_template":"Remind me to drink water"}""",
                AGENT_SCOPE,
            )
        val json = JSONObject(response)

        assertTrue(json.getBoolean("ok"))
        assertTrue(json.getBoolean("requires_confirmation"))
        assertEquals("create", json.getString("action"))
        assertEquals("proposal-1", json.getString("proposal_id"))
        assertTrue(json.getString("summary").contains("Drink water"))
        assertTrue(json.getString("summary").contains("23:00"))
        assertEquals(
            RoutineChatToolService.CONFIRMATION_INSTRUCTIONS,
            json.getString("instructions"),
        )

        assertTrue(harness.routineDao.routines.value.isEmpty())
        val proposal = harness.proposalRepository.observeForScope(AGENT_SCOPE).first().single()
        assertEquals(RoutineProposalStatus.PENDING, proposal.status)
        assertEquals(RoutineProposalAction.CREATE, proposal.action)
        assertEquals(AGENT_SCOPE, proposal.scopeId)
        val routine = proposal.payload.proposedRoutine!!
        assertEquals("routine-new", routine.id)
        assertEquals("Drink water", routine.name)
        assertTrue(routine.enabled)
        val trigger = routine.trigger as RoutineTrigger.Time
        assertEquals(1380, trigger.minuteOfDay)
        assertEquals(RoutineTrigger.Time.ALL_DAYS, trigger.daysOfWeek)
        val action = routine.action as RoutineAction.AgentPrompt
        assertNull(action.agentId)
        assertEquals("Remind me to drink water", action.promptTemplate)
        assertEquals(RoutineNotifyPolicy.SUMMARY, action.notifyPolicy)
    }

    @Test
    @DisplayName("create accepts the terminal scope and every supported trigger")
    fun `create supports terminal scope and trigger kinds`() = runTest {
        val harness = harness()

        val charging =
            harness.service.handle(
                """{"action":"create","name":"Charger","charging_on_connect":true,"prompt_template":"Summarize"}""",
                RoutineChatScope.TERMINAL_SCOPE,
            )
        assertTrue(JSONObject(charging).getBoolean("ok"))
        val chargingRoutine =
            harness.proposalRepository.observeForScope(RoutineChatScope.TERMINAL_SCOPE)
                .first()
                .single()
                .payload
                .proposedRoutine!!
        assertEquals(RoutineTrigger.Charging(onConnect = true), chargingRoutine.trigger)

        val app =
            harness.service.handle(
                """{"action":"create","name":"App open","app_package":"com.example.app","prompt_template":"Hi"}""",
                AGENT_SCOPE,
            )
        assertTrue(JSONObject(app).getBoolean("ok"))

        val notification =
            harness.service.handle(
                """{"action":"create","name":"Notify","notification_packages":["com.example.chat"],"notification_keyword":"urgent","prompt_template":"Hi"}""",
                AGENT_SCOPE,
            )
        assertTrue(JSONObject(notification).getBoolean("ok"))

        val location =
            harness.service.handle(
                """{"action":"create","name":"Home","place_label":"Home","latitude":37.77,"longitude":-122.42,"radius_meters":150,"location_enter":true,"prompt_template":"Welcome home"}""",
                AGENT_SCOPE,
            )
        assertTrue(JSONObject(location).getBoolean("ok"))

        val proposals = harness.proposalDao.proposals.value
        assertEquals(4, proposals.size)
        val triggers = proposals.mapNotNull { it.toModel().payload.proposedRoutine?.trigger }
        assertTrue(triggers.any { it is RoutineTrigger.AppOpened })
        assertTrue(triggers.any { it is RoutineTrigger.NotificationPosted })
        assertTrue(triggers.any { it is RoutineTrigger.Location })
        val notificationTrigger = triggers.filterIsInstance<RoutineTrigger.NotificationPosted>().single()
        assertEquals(setOf("com.example.chat"), notificationTrigger.packageNames)
        assertEquals("urgent", notificationTrigger.keyword)
        val locationTrigger = triggers.filterIsInstance<RoutineTrigger.Location>().single()
        assertEquals("Home", locationTrigger.place.label)
        assertEquals(37.77, locationTrigger.place.latitude, 0.0)
        assertEquals(-122.42, locationTrigger.place.longitude, 0.0)
    }

    @Test
    @DisplayName("create resolves agent names and rejects missing, disabled, or ambiguous agents")
    fun `create resolves agent selection with validation`() = runTest {
        val harness = harness()

        val resolved =
            harness.service.handle(
                """{"action":"create","name":"Research brief","time_of_day":"8am","prompt_template":"Brief me","agent_name":"research"}""",
                AGENT_SCOPE,
            )
        assertTrue(JSONObject(resolved).getBoolean("ok"))
        val created =
            harness.proposalRepository.observeForScope(AGENT_SCOPE).first().single()
        assertEquals(
            "agent-2",
            (created.payload.proposedRoutine!!.action as RoutineAction.AgentPrompt).agentId,
        )

        val missing =
            JSONObject(
                harness.service.handle(
                    """{"action":"create","name":"x","time_of_day":"8am","prompt_template":"Hi","agent_name":"Nobody"}""",
                    AGENT_SCOPE,
                ),
            )
        assertFalse(missing.getBoolean("ok"))
        assertTrue(missing.getJSONObject("field_errors").getString("agent_name").contains("not found"))

        val disabled =
            JSONObject(
                harness.service.handle(
                    """{"action":"create","name":"x","time_of_day":"8am","prompt_template":"Hi","agent_id":"agent-3"}""",
                    AGENT_SCOPE,
                ),
            )
        assertFalse(disabled.getBoolean("ok"))
        assertTrue(disabled.getJSONObject("field_errors").getString("agent_id").contains("disabled"))

        val ambiguous =
            JSONObject(
                harness.service.handle(
                    """{"action":"create","name":"x","time_of_day":"8am","prompt_template":"Hi","agent_name":"Twin"}""",
                    AGENT_SCOPE,
                ),
            )
        assertFalse(ambiguous.getBoolean("ok"))
        assertTrue(
            ambiguous.getJSONObject("field_errors").getString("agent_name")
                .contains("Multiple agents"),
        )

        // Only the first successful create persisted a proposal.
        assertEquals(1, harness.proposalDao.proposals.value.size)
    }

    @Test
    @DisplayName("create surfaces validation and active-hours field errors")
    fun `create returns field errors for invalid input`() = runTest {
        val harness = harness()

        val missingFields =
            JSONObject(
                harness.service.handle(
                    """{"action":"create","time_of_day":"8am"}""",
                    AGENT_SCOPE,
                ),
            )
        assertFalse(missingFields.getBoolean("ok"))
        val missingErrors = missingFields.getJSONObject("field_errors")
        assertEquals("Name is required", missingErrors.getString("name"))
        assertEquals("Prompt is required", missingErrors.getString("prompt_template"))

        val oneSidedHours =
            JSONObject(
                harness.service.handle(
                    """{"action":"create","name":"x","time_of_day":"8am","prompt_template":"Hi","active_hours_start":8}""",
                    AGENT_SCOPE,
                ),
            )
        assertFalse(oneSidedHours.getBoolean("ok"))
        assertTrue(
            oneSidedHours.getJSONObject("field_errors").getString("active_hours_end")
                .contains("Provide active_hours_end"),
        )

        val equalHours =
            JSONObject(
                harness.service.handle(
                    """{"action":"create","name":"x","time_of_day":"8am","prompt_template":"Hi","active_hours_start":8,"active_hours_end":8}""",
                    AGENT_SCOPE,
                ),
            )
        assertFalse(equalHours.getBoolean("ok"))
        assertTrue(equalHours.getJSONObject("field_errors").has("active_hours_start"))

        assertTrue(harness.proposalDao.proposals.value.isEmpty())
        assertTrue(harness.routineDao.routines.value.isEmpty())
    }

    @Test
    @DisplayName("update creates a pending proposal overriding only supplied fields")
    fun `update creates pending proposal with partial overrides`() = runTest {
        val harness = harness()
        harness.routineRepository.saveRoutine(
            routine(
                agentId = "agent-2",
                constraints =
                    RoutineConstraints(
                        activeDays = setOf(1, 2, 3, 4, 5),
                        activeHoursStart = 9,
                        activeHoursEnd = 17,
                        minIntervalMinutes = 15,
                        maxRunsPerDay = 4,
                        requireCharging = true,
                    ),
            ),
        )

        val response =
            harness.service.handle(
                """{"action":"update","routine_id":"routine-1","time_of_day":"10pm"}""",
                AGENT_SCOPE,
            )
        val json = JSONObject(response)

        assertTrue(json.getBoolean("ok"))
        assertEquals("update", json.getString("action"))
        assertTrue(json.getBoolean("requires_confirmation"))
        val proposal = harness.proposalRepository.observeForScope(AGENT_SCOPE).first().single()
        assertEquals(RoutineProposalAction.UPDATE, proposal.action)
        assertEquals(RoutineProposalStatus.PENDING, proposal.status)
        assertEquals("routine-1", proposal.payload.targetRoutineId)
        assertEquals("routine-1", proposal.payload.targetRoutineSnapshot?.id)
        assertEquals(200L, proposal.payload.expectedUpdatedAtEpochMs)
        val proposed = proposal.payload.proposedRoutine!!
        assertEquals("routine-1", proposed.id)
        assertEquals("Drink water", proposed.name)
        assertEquals(1320, (proposed.trigger as RoutineTrigger.Time).minuteOfDay)
        assertEquals(RoutineTrigger.Time.ALL_DAYS, (proposed.trigger as RoutineTrigger.Time).daysOfWeek)
        assertEquals(100L, proposed.createdAtEpochMs)
        val action = proposed.action as RoutineAction.AgentPrompt
        assertEquals("agent-2", action.agentId)
        assertEquals("Remind me to drink water", action.promptTemplate)
        assertEquals(setOf(1, 2, 3, 4, 5), proposed.constraints.activeDays)
        assertEquals(9, proposed.constraints.activeHoursStart)
        assertEquals(17, proposed.constraints.activeHoursEnd)
        assertEquals(15, proposed.constraints.minIntervalMinutes)
        assertEquals(4, proposed.constraints.maxRunsPerDay)
        assertTrue(proposed.constraints.requireCharging)

        // Existing routine is unchanged until the card is confirmed.
        val stored = harness.routineRepository.getRoutine("routine-1")!!
        assertEquals(1380, (stored.trigger as RoutineTrigger.Time).minuteOfDay)
        assertEquals(200L, stored.updatedAtEpochMs)
    }

    @Test
    @DisplayName("update supports agent reset, trigger switch, and active-hours clearing")
    fun `update supports agent reset trigger switch and clearing hours`() = runTest {
        val harness = harness()
        harness.routineRepository.saveRoutine(
            routine(
                agentId = "agent-2",
                constraints = RoutineConstraints(activeHoursStart = 9, activeHoursEnd = 17),
            ),
        )

        val resetResponse =
            harness.service.handle(
                """{"action":"update","routine_id":"routine-1","agent_id":null,"active_hours_start":null}""",
                AGENT_SCOPE,
            )
        assertTrue(JSONObject(resetResponse).getBoolean("ok"))
        val resetProposal =
            harness.proposalRepository.observeForScope(AGENT_SCOPE).first().single()
        val resetRoutine = resetProposal.payload.proposedRoutine!!
        assertNull((resetRoutine.action as RoutineAction.AgentPrompt).agentId)
        assertNull(resetRoutine.constraints.activeHoursStart)
        assertNull(resetRoutine.constraints.activeHoursEnd)

        val switchResponse =
            harness.service.handle(
                """{"action":"update","routine_id":"routine-1","trigger_type":"charging","charging_on_connect":false,"agent_name":"Research"}""",
                AGENT_SCOPE,
            )
        assertTrue(JSONObject(switchResponse).getBoolean("ok"))
        val proposals = harness.proposalRepository.observeForScope(AGENT_SCOPE).first()
        val switched = proposals.last().payload.proposedRoutine!!
        assertEquals(RoutineTrigger.Charging(onConnect = false), switched.trigger)
        assertEquals(
            "agent-2",
            (switched.action as RoutineAction.AgentPrompt).agentId,
        )
    }

    @Test
    @DisplayName("update, delete, enable, and disable validate target existence")
    fun `management actions validate routine id and existence`() = runTest {
        val harness = harness()

        for (action in listOf("update", "delete", "enable", "disable")) {
            val missingId =
                JSONObject(
                    harness.service.handle(
                        """{"action":"$action","name":"Ignored"}""",
                        AGENT_SCOPE,
                    ),
                )
            assertFalse(missingId.getBoolean("ok"))
            assertTrue(missingId.getJSONObject("field_errors").has("routine_id"))

            val missingRoutine =
                JSONObject(
                    harness.service.handle(
                        """{"action":"$action","routine_id":"nope"}""",
                        AGENT_SCOPE,
                    ),
                )
            assertFalse(missingRoutine.getBoolean("ok"))
            assertEquals("Routine not found", missingRoutine.getString("error"))
            assertTrue(
                missingRoutine.getJSONObject("field_errors").getString("routine_id")
                    .contains("nope"),
            )
        }
        assertTrue(harness.proposalDao.proposals.value.isEmpty())
    }

    @Test
    @DisplayName("delete, enable, and disable create pending target proposals only")
    fun `delete enable disable create pending proposals`() = runTest {
        val harness = harness()
        harness.routineRepository.saveRoutine(routine(id = "enabled-routine", name = "Enabled"))
        harness.routineRepository.saveRoutine(
            routine(id = "disabled-routine", name = "Disabled", enabled = false),
        )

        val delete =
            JSONObject(
                harness.service.handle(
                    """{"action":"delete","routine_id":"enabled-routine"}""",
                    AGENT_SCOPE,
                ),
            )
        assertTrue(delete.getBoolean("ok"))
        assertEquals("delete", delete.getString("action"))
        assertTrue(delete.getString("summary").contains("Delete"))
        assertTrue(delete.getString("summary").contains("Enabled"))

        val disable =
            JSONObject(
                harness.service.handle(
                    """{"action":"disable","routine_id":"enabled-routine"}""",
                    AGENT_SCOPE,
                ),
            )
        assertTrue(disable.getBoolean("ok"))
        assertEquals("disable", disable.getString("action"))

        val enable =
            JSONObject(
                harness.service.handle(
                    """{"action":"enable","routine_id":"disabled-routine"}""",
                    AGENT_SCOPE,
                ),
            )
        assertTrue(enable.getBoolean("ok"))
        assertEquals("enable", enable.getString("action"))

        val alreadyEnabled =
            JSONObject(
                harness.service.handle(
                    """{"action":"enable","routine_id":"enabled-routine"}""",
                    AGENT_SCOPE,
                ),
            )
        assertFalse(alreadyEnabled.getBoolean("ok"))
        assertTrue(alreadyEnabled.getString("error").contains("already enabled"))

        val alreadyDisabled =
            JSONObject(
                harness.service.handle(
                    """{"action":"disable","routine_id":"disabled-routine"}""",
                    AGENT_SCOPE,
                ),
            )
        assertFalse(alreadyDisabled.getBoolean("ok"))
        assertTrue(alreadyDisabled.getString("error").contains("already disabled"))

        val proposals = harness.proposalRepository.observeForScope(AGENT_SCOPE).first()
        assertEquals(3, proposals.size)
        assertEquals(
            listOf(
                RoutineProposalAction.DELETE,
                RoutineProposalAction.DISABLE,
                RoutineProposalAction.ENABLE,
            ),
            proposals.map { it.action },
        )
        assertEquals("enabled-routine", proposals[0].payload.targetRoutineId)
        assertEquals("enabled-routine", proposals[1].payload.targetRoutineId)
        assertEquals("disabled-routine", proposals[2].payload.targetRoutineId)
        assertTrue(proposals.all { it.status == RoutineProposalStatus.PENDING })
        // Target routines are untouched until confirmed.
        assertTrue(harness.routineRepository.getRoutine("enabled-routine")!!.enabled)
        assertFalse(harness.routineRepository.getRoutine("disabled-routine")!!.enabled)
    }

    @Test
    @DisplayName("list returns routines, agents, summaries, next-run, and master switch state")
    fun `list returns routines agents and master switch`() = runTest {
        val harness = harness(masterSwitchEnabled = false)
        harness.routineRepository.saveRoutine(
            routine(
                id = "routine-water",
                name = "Water",
                trigger = RoutineTrigger.Time(minuteOfDay = 23 * 60),
                agentId = "agent-2",
            ),
        )
        harness.routineRepository.saveRoutine(
            routine(
                id = "routine-brief",
                name = "Brief",
                enabled = false,
                trigger = RoutineTrigger.Charging(onConnect = true),
                constraints = RoutineConstraints(requireCharging = true, requireNetwork = false),
            ),
        )

        val json = JSONObject(harness.service.handle("""{"action":"list"}""", AGENT_SCOPE))

        assertTrue(json.getBoolean("ok"))
        assertFalse(json.getBoolean("master_switch_enabled"))
        val agents = json.getJSONArray("agents")
        assertEquals(5, agents.length())
        val master = agents.getJSONObject(0)
        assertTrue(master.getBoolean("is_master"))
        val routines = json.getJSONArray("routines")
        assertEquals(2, routines.length())

        val brief = routines.getJSONObject(0)
        assertEquals("routine-brief", brief.getString("id"))
        assertEquals("Brief", brief.getString("name"))
        assertFalse(brief.getBoolean("enabled"))
        assertEquals("charging", brief.getString("trigger_type"))
        assertEquals("When charger connects", brief.getString("trigger_summary"))
        assertTrue(brief.getString("constraints_summary").contains("charging only"))
        assertTrue(brief.getString("action_summary").contains("Master agent"))
        assertTrue(brief.isNull("next_run_at_epoch_ms"))

        val fallbackHarness = harness(agents = defaultAgents().drop(1))
        fallbackHarness.routineRepository.saveRoutine(
            routine(
                id = "routine-fallback",
                name = "Fallback brief",
                trigger = RoutineTrigger.Time(minuteOfDay = 8 * 60),
            ),
        )
        val fallbackJson = JSONObject(fallbackHarness.service.handle("""{"action":"list"}""", AGENT_SCOPE))
        assertTrue(
            fallbackJson
                .getJSONArray("routines")
                .getJSONObject(0)
                .getString("action_summary")
                .contains("Research"),
        )

        val water = routines.getJSONObject(1)
        assertEquals("routine-water", water.getString("id"))
        assertEquals("time", water.getString("trigger_type"))
        assertEquals("Daily at 23:00", water.getString("trigger_summary"))
        assertTrue(water.getString("action_summary").contains("Ask Research:"))
        assertEquals(
            harness.routineRepository.getNextRunAt("routine-water"),
            water.getLong("next_run_at_epoch_ms"),
        )

        val enabledSwitch =
            harness(masterSwitchEnabled = true).service.handle("""{"action":"list"}""", AGENT_SCOPE)
        assertTrue(JSONObject(enabledSwitch).getBoolean("master_switch_enabled"))
    }

    @Test
    @DisplayName("get returns the full routine definition for editing")
    fun `get returns full routine definition`() = runTest {
        val harness = harness()
        harness.routineRepository.saveRoutine(
            routine(
                agentId = "agent-2",
                constraints =
                    RoutineConstraints(
                        activeDays = setOf(1, 2, 3, 4, 5),
                        activeHoursStart = 9,
                        activeHoursEnd = 17,
                        minIntervalMinutes = 10,
                        maxRunsPerDay = 6,
                        requireCharging = true,
                        requireNetwork = false,
                    ),
                notifyPolicy = RoutineNotifyPolicy.FULL,
            ),
        )

        val json =
            JSONObject(
                harness.service.handle(
                    """{"action":"get","routine_id":"routine-1"}""",
                    AGENT_SCOPE,
                ),
            )

        assertTrue(json.getBoolean("ok"))
        val routine = json.getJSONObject("routine")
        assertEquals("routine-1", routine.getString("id"))
        assertEquals("Drink water", routine.getString("name"))
        assertTrue(routine.getBoolean("enabled"))
        assertEquals("time", routine.getString("trigger_type"))
        assertEquals(1380, routine.getInt("minute_of_day"))
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), routine.getJSONArray("days_of_week").toIntList())
        assertEquals(listOf(1, 2, 3, 4, 5), routine.getJSONArray("active_days").toIntList())
        assertEquals(9, routine.getInt("active_hours_start"))
        assertEquals(17, routine.getInt("active_hours_end"))
        assertEquals(10, routine.getInt("min_interval_minutes"))
        assertEquals(6, routine.getInt("max_runs_per_day"))
        assertTrue(routine.getBoolean("require_charging"))
        assertFalse(routine.getBoolean("require_network"))
        assertFalse(routine.getBoolean("requires_notification_access"))
        assertEquals("agent-2", routine.getString("agent_id"))
        assertEquals("Research", routine.getString("agent_name"))
        assertEquals("Remind me to drink water", routine.getString("prompt_template"))
        assertEquals("full", routine.getString("notify_policy"))
        assertEquals(100L, routine.getLong("created_at_epoch_ms"))
        assertEquals(200L, routine.getLong("updated_at_epoch_ms"))
        assertEquals(
            harness.routineRepository.getNextRunAt("routine-1"),
            routine.getLong("next_run_at_epoch_ms"),
        )
    }

    @Test
    @DisplayName("get returns trigger-specific fields for non-time triggers")
    fun `get returns trigger specific fields`() = runTest {
        val harness = harness()
        harness.routineRepository.saveRoutine(
            routine(
                id = "location-routine",
                trigger =
                    RoutineTrigger.Location(
                        place = com.zeroclaw.android.routine.RoutinePlace("Home", 37.77, -122.42, 120f),
                        enter = false,
                    ),
            ),
        )

        val routine =
            JSONObject(
                harness.service.handle(
                    """{"action":"get","routine_id":"location-routine"}""",
                    AGENT_SCOPE,
                ),
            ).getJSONObject("routine")
        assertEquals("location", routine.getString("trigger_type"))
        assertEquals("Home", routine.getString("place_label"))
        assertEquals(37.77, routine.getDouble("latitude"), 0.0)
        assertEquals(-122.42, routine.getDouble("longitude"), 0.0)
        assertEquals(120.0, routine.getDouble("radius_meters"), 0.0)
        assertFalse(routine.getBoolean("location_enter"))
        assertTrue(routine.isNull("agent_id"))
        assertTrue(routine.isNull("agent_name"))
        assertTrue(routine.isNull("active_hours_start"))
        assertTrue(routine.isNull("next_run_at_epoch_ms"))
    }

    @Test
    @DisplayName("background and invalid scopes reject every action")
    fun `background and invalid scopes reject all actions`() = runTest {
        val harness = harness()
        val payloads =
            mapOf(
                "list" to """{"action":"list"}""",
                "get" to """{"action":"get","routine_id":"r1"}""",
                "create" to """{"action":"create","name":"x","time_of_day":"8am","prompt_template":"Hi"}""",
                "update" to """{"action":"update","routine_id":"r1","name":"x"}""",
                "delete" to """{"action":"delete","routine_id":"r1"}""",
                "enable" to """{"action":"enable","routine_id":"r1"}""",
                "disable" to """{"action":"disable","routine_id":"r1"}""",
            )
        for ((name, params) in payloads) {
            for (scope in listOf(RoutineChatScope.BACKGROUND_SCOPE, "invalid", "agent:", null)) {
                val json = JSONObject(harness.service.handle(params, scope))
                assertFalse(json.getBoolean("ok"), "$name should fail for scope $scope")
                assertEquals(
                    RoutineChatToolService.BACKGROUND_SCOPE_REJECTION,
                    json.getString("error"),
                )
            }
        }
        assertTrue(harness.proposalDao.proposals.value.isEmpty())
        assertTrue(harness.routineDao.routines.value.isEmpty())
    }

    @Test
    @DisplayName("malformed arguments return structured errors")
    fun `malformed arguments return structured errors`() = runTest {
        val harness = harness()

        val malformed = JSONObject(harness.service.handle("{oops", AGENT_SCOPE))
        assertFalse(malformed.getBoolean("ok"))
        assertTrue(malformed.getString("error").contains("Invalid routine tool arguments"))

        val missingAction = JSONObject(harness.service.handle("""{"name":"x"}""", AGENT_SCOPE))
        assertFalse(missingAction.getBoolean("ok"))
        assertTrue(
            missingAction.getJSONObject("field_errors").getString("action").contains("required"),
        )

        val unknownAction =
            JSONObject(harness.service.handle("""{"action":"teleport"}""", AGENT_SCOPE))
        assertFalse(unknownAction.getBoolean("ok"))
        assertTrue(
            unknownAction.getJSONObject("field_errors").getString("action")
                .contains("Unsupported action"),
        )
        assertTrue(harness.proposalDao.proposals.value.isEmpty())
    }

    private suspend fun harness(
        masterSwitchEnabled: Boolean = false,
        agents: List<Agent> = defaultAgents(),
    ): Harness {
        val proposalDao = FakeRoutineProposalDao()
        val routineDao = FakeRoutineDao()
        val agentRepository = FakeAgentRepository(agents)
        val settings =
            TestSettingsRepository().also {
                it.setProactiveRoutinesEnabled(masterSwitchEnabled)
            }
        val scheduler = FakeRoutineWorkScheduler()
        val proposalRepository = RoutineProposalRepository(proposalDao)
        val routineRepository =
            RoutineRepository(
                dao = routineDao,
                clock = { now },
                zoneProvider = { zone },
            )
        var nextProposalId = 1
        val manager =
            RoutineProposalManager(
                proposalRepository = proposalRepository,
                routineRepository = routineRepository,
                settingsRepository = settings,
                workScheduler = scheduler,
                clock = { now },
                idGenerator = { "proposal-${nextProposalId++}" },
            )
        val service =
            RoutineChatToolService(
                proposalManager = manager,
                routineRepository = routineRepository,
                agentRepository = agentRepository,
                settingsRepository = settings,
                clock = { now },
                idGenerator = { "routine-new" },
            )
        return Harness(
            service = service,
            routineDao = routineDao,
            proposalDao = proposalDao,
            routineRepository = routineRepository,
            proposalRepository = proposalRepository,
            settings = settings,
        )
    }

    private fun defaultAgents(): List<Agent> =
        listOf(
            Agent(
                id = "master-1",
                name = "Master",
                provider = "openai",
                modelName = "gpt-4o",
                role = AgentRole.MASTER,
                isMaster = true,
            ),
            Agent(
                id = "agent-2",
                name = "Research",
                provider = "openai",
                modelName = "gpt-4o",
            ),
            Agent(
                id = "agent-3",
                name = "Disabled",
                provider = "openai",
                modelName = "gpt-4o",
                isEnabled = false,
            ),
            Agent(
                id = "agent-4",
                name = "Twin",
                provider = "openai",
                modelName = "gpt-4o",
            ),
            Agent(
                id = "agent-5",
                name = "Twin",
                provider = "openai",
                modelName = "gpt-4o",
            ),
        )

    private fun routine(
        id: String = "routine-1",
        name: String = "Drink water",
        enabled: Boolean = true,
        trigger: RoutineTrigger = RoutineTrigger.Time(minuteOfDay = 23 * 60),
        constraints: RoutineConstraints = RoutineConstraints(),
        agentId: String? = null,
        promptTemplate: String = "Remind me to drink water",
        notifyPolicy: RoutineNotifyPolicy = RoutineNotifyPolicy.SUMMARY,
        createdAtEpochMs: Long = 100L,
        updatedAtEpochMs: Long = 200L,
    ): Routine =
        Routine(
            id = id,
            name = name,
            enabled = enabled,
            trigger = trigger,
            constraints = constraints,
            action =
                RoutineAction.AgentPrompt(
                    agentId = agentId,
                    promptTemplate = promptTemplate,
                    notifyPolicy = notifyPolicy,
                ),
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs,
        )

    private fun JSONArray.toIntList(): List<Int> = (0 until length()).map { getInt(it) }

    private fun com.zeroclaw.android.data.local.entity.RoutineProposalEntity.toModel() =
        com.zeroclaw.android.routine.RoutineProposal(
            id = id,
            scopeId = scopeId,
            action = RoutineProposalAction.valueOf(action),
            status = RoutineProposalStatus.valueOf(status),
            payload = com.zeroclaw.android.routine.RoutineProposalJson.decodePayload(payloadJson),
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs,
            resolvedRoutineId = resolvedRoutineId,
            errorMessage = errorMessage,
        )

    private data class Harness(
        val service: RoutineChatToolService,
        val routineDao: FakeRoutineDao,
        val proposalDao: FakeRoutineProposalDao,
        val routineRepository: RoutineRepository,
        val proposalRepository: RoutineProposalRepository,
        val settings: TestSettingsRepository,
    )

    private companion object {
        private const val AGENT_SCOPE = "agent:family-1"
    }
}
