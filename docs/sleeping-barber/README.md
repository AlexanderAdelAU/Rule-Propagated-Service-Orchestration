# Sleeping Barber — editor-generated live research probe

One Node: T_in (Edge) → P1 (HaircutService) → T_out (Edge) → Terminate.
The CI job starts with a blank actual Swing Canvas under Xvfb, draws and connects
elements using the canvas's mouse handlers, selects the HaircutService catalogue
contract, and validates the design. It opens the real Deploy panel, assigns P1,
validates, saves with the panel serializer and links the deployment (the filename
chooser alone is omitted, as in DeployFlowCheck). It saves/reopens the editor
model, validates again, and uses the actual Create Build and Run dialog's
createFiles method. There is no checked-in hand-authored model, deployment,
profile or launcher. Generated files and a canvas screenshot are in the CI
artifacts; the subsequent run uses exactly these definitions.

The test-only business service and catalogue entry are installed in the isolated
CI checkout, not the shared catalogue on the branch. No generic runtime changes.
The editor's normal arrival schedule is kept as evidence. The experiment uses
the existing Ant eg1.trigger.file parameter for a separate overload stimulus,
and a copied host template with maxQueue=1, below the editor's T_in buffer of 3, so the observed queue limit must come from the deployed model under the new main QueueCapacity implementation. The shared host default of 50 is unchanged. Each scenario's lifetime is set through
the Build and Run dialog (60 or 3 seconds). The service takes two seconds.

27 arrivals: one at 0ms, 12 at 1000ms, one at 12000ms, 12 at 13000ms, one at
25000ms. Verify actual generator identities, runtime logs and Monitor records
for terminal conservation, max queue three, no overlapping calls, recovery,
and whether a token can enter P1 beyond its deadline. No runtime fixes until
the editor-generated run is reviewed. This is a reproducible timing probe,
not an exhaustive race-condition proof.

Baseline: main 5519b2d01d15813b5e6afaebd71b026151ff36e0. Test files only; no runtime changes.

This run uses the dequeue-only expiry correction at 043017d5f93588563cacb6e3d415c8b24f4059b3. Join expiry is deliberately unchanged.
