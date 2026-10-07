import { defineCloudflareConfig } from '@opennextjs/cloudflare';

// Sin caché incremental en esta fase: `revalidate: 60` vive en memoria del isolate y `revalidateTag` es no-op.
export default defineCloudflareConfig({});
