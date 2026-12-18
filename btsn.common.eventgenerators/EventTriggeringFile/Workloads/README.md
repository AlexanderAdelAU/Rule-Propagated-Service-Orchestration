# Authored arrival schedules

Choose a CSV here in the Process Editor's Event Triggering File Name dropdown. Each row is `time_ms,0,count` (no header), with a unique non-negative integer time and positive integer count. A selected file controls arrivals instead of the regular Rate and Build token count. Build references it without replacing it; generated schedules remain in the parent directory. Initial markings cannot use arrival schedules. These files describe workload timing, not token business data.
