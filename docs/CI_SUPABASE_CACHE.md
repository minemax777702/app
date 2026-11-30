# Supabase UI capture acceleration

Beta selects local, slim or full from the exact selected capture routes. Empty or unknown routes and adaptive audits always use full; Stable always uses full. Local routes still build the same isolated APK with the pinned public local anon key, without connecting to a hosted project.

Slim excludes Studio, postgres-meta, Logflare and Vector; PostgreSQL, Auth, REST, gateway, Realtime, Storage, mail and Edge Runtime remain enabled. Startup failure retries the full stack. Fixture verification (real Auth and RLS REST) and migration order are unchanged.

The Docker prefetch uses four parallel pulls and falls back to CLI-managed pulls. Only the PostgreSQL image is cached, with CLI version, architecture and manifest in the key; max compressed archive size 1 GiB. Cache restoration/publishing errors are nonfatal. No database or session state is cached. The cache is created after capture on a miss, so cold runs may cost more. Warm runs may still be slower than registry pulls; compare logs before expanding the cache.

The disposable stack starts in parallel with Java/SDK/Gradle and isolated APK setup. The capture step waits for successful seed/verification. The public local key derived from the pinned CLI is checked against the actual stack. On CLI changes update the manifest/key contract together. A local-only run must not require Auth.

Measure cold and warm runs with the same scenario selection and code, including cache archive/upload and restore timings, not just supabase start. No claim of speedup until measured.
