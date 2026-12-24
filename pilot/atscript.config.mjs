import dbPlugin from '@atscript/db/plugin'
import { PostgresPlugin } from '@atscript/db-postgres/plugin'
import wf from '@atscript/moost-wf/plugin'
import ui from '@atscript/ui/plugin'

export default {
  rootDir: 'src/main/atscript',
  plugins: [dbPlugin(), PostgresPlugin(), ui(), wf()],
  // `asc db sync` creates the tables here; the Java classes are generated for the same columns
  db: {
    adapter: '@atscript/db-postgres',
    connection: process.env.DATABASE_URL ?? 'postgresql://postgres:pilot@127.0.0.1:55432/house',
  },
}
