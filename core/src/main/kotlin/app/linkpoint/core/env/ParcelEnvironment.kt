package app.linkpoint.core.env

/**
 * Parcel environment (design §6, W-4; session 215).
 *
 * The official viewer requests the environment per parcel, not just per region
 * (`LLEnvironment::coroRequestEnvironment`, `llenvironment.cpp:1977`, cf58687):
 * the parcel id is the parcel's S32 LocalID (`llparcel.h:372`), `?parcelid=<id>`
 * is appended only when the id is valid (`INVALID_PARCEL_ID = -1`,
 * `llparcel.h:104`; `:1990-1995`), and the region path is
 * `requestParcel(INVALID_PARCEL_ID)` (`:1834-1836`). The re-request trigger is
 * the sim-pushed ParcelProperties message: `processParcelProperties` calls
 * `gAgent.changeParcels()` (`llviewerparcelmgr.cpp:1786`), which fires the
 * parcel-changed callback (`llagent.cpp:986-991`) into `onParcelChange()`
 * (`llenvironment.cpp:1032-1039`), which reads the agent parcel's LocalID and
 * calls `requestParcel(parcel_id)`; a same-parcel environment-version change
 * re-requests directly (`llviewerparcelmgr.cpp:1797`). The viewer applies the
 * response on arrival, with a transition (`recordEnvironment`, `:1741`).
 *
 * OpenSim honours the parameter (`EnvironmentModule.cs:454-489`, master
 * 0dc81fda): missing/`-1` → the region environment (`:476-477`); a valid
 * LocalID with `AllowEnvironmentOverride` → the parcel's own
 * `LandData.Environment` (`:482-484`); otherwise a default environment
 * (`ViewerEnvironment.DefaultToOSD`, `:486-489`) — and that default is a
 * stub with NO day cycle, sky, or water (`ViewerEnvironment.cs:533-552`:
 * only `is_default`, `region_id`, `track_altitudes`, `parcel_id`), so the
 * trunk's `fromLlsd` returns null for it and the region environment stays
 * put: entering a parcel with no own environment never clobbers the region
 * day cycle. A forced avatar environment (`sp.Environment`) overrides the
 * parcel id entirely (`:474-475`). OpenSim pushes ParcelProperties over
 * the event queue when the agent crosses a parcel
 * (`LandManagementModule.cs:541-559` → `SendLandUpdate` → `LLClientView.cs:6500`,
 * `eq.StartEvent("ParcelProperties")` `:6517`), carrying a
 * `ParcelEnvironmentBlock` (`:6618-6620`) with `ParcelEnvironmentVersion`
 * (S32) and `RegionAllowEnvironmentOverride` (BOOL).
 *
 * Trunk note: the viewer consumes ParcelProperties over UDP
 * (`llstartup.cpp:3053`, `message_template.msg:4501` "UDPDeprecated") and no
 * viewer event-queue handler for it was found — the trunk consumes it over the
 * event queue, which is the OpenSim-faithful path, not the viewer's.
 */
object ParcelEnvironment {
    /** The ExtEnvironment request URL for a parcel: `?parcelid=<id>` only for a valid parcel LocalID (>= 0); the region default otherwise (no query — the viewer omits it). */
    fun environmentUrl(base: String, parcelLocalId: Int?): String =
        if (parcelLocalId != null && parcelLocalId >= 0) "$base?parcelid=$parcelLocalId" else base
}

/**
 * Dedupe for ExtEnvironment re-fetches: at most one fetch per parcel id (plus
 * one region fetch), reset on region change. A repeated ParcelProperties for
 * the parcel we already fetched does not re-fetch; a different parcel does.
 * A same-parcel environment-version change also re-fetches (the viewer does
 * this directly, `llviewerparcelmgr.cpp:1797`): the version comes from the
 * `ParcelEnvironmentBlock` in the ParcelProperties message
 * (`LLClientView.cs:6618-6620`, OpenSim master 0dc81fda) — `-1` means the
 * parcel uses the region settings, `>= 0` is the parcel environment's own
 * version counter (0 is a valid first version); `-2` is a viewer-only
 * unset sentinel, never sent by OpenSim. When the block is absent the
 * version is unknown and only the parcel change triggers a fetch.
 */
class ParcelEnvironmentTracker {
    /** Fetched parcels and the environment version each fetch returned (null when the block was absent). */
    private val fetched = mutableMapOf<Int?, Int?>()

    /**
     * True when this parcel id / environment version has not been fetched yet.
     * Records the decision: a second call with the same id and version returns
     * false until [reset] — returning to a parcel (or the region) already
     * fetched does not re-fetch. A version seen for the first time for a
     * parcel we already fetched does not re-fetch — the fetch at the parcel
     * change already returned that version's environment — but the version is
     * recorded, so a later change from it does.
     */
    fun shouldFetch(parcelLocalId: Int?, envVersion: Int? = null): Boolean {
        if (!fetched.containsKey(parcelLocalId)) {
            fetched[parcelLocalId] = envVersion
            return true
        }
        val known = fetched[parcelLocalId]
        if (envVersion != null && known == null) {
            // First version seen for this parcel: record it, no re-fetch owed.
            fetched[parcelLocalId] = envVersion
            return false
        }
        if (envVersion != null && known != null && envVersion != known) {
            fetched[parcelLocalId] = envVersion
            return true
        }
        return false
    }

    fun reset() {
        fetched.clear()
    }
}
