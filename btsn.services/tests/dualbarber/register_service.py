"""Verify/register the ordinary haircut capability; never write process or deployment definitions."""
import json
from pathlib import Path
service = dict(service="HaircutService", implementationClass="org.btsn.services.HaircutService",
               operation="processToken", inputs=["data"], returnAttribute="decision",
               resultType="boolean", status="active",
               description="A two-second haircut; no orchestration logic.",
               returns="true after the haircut completes. Route on true from T_out; BUFFER_FULL is an infrastructure outcome, not a service return.")
for name in ("btsn.common/BusinessServiceDefinitions/petrinet/PetriNetModels.json", "btsn.services/catalogues/StochasticService.json"):
    path=Path(name)
    catalogue=json.loads(path.read_text())
    expected = {**service, "status": "preserved-unbound" if "catalogues/" in name else "active"}
    existing = [s for s in catalogue["services"] if s["service"] == "HaircutService"]
    if existing:
        assert existing == [expected], "Permanent example and acceptance capability differ"
    else:
        catalogue["services"].append(expected)
        path.write_text(json.dumps(catalogue, indent=2)+"\n")
