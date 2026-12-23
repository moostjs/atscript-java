import dbPlugin from '@atscript/db/plugin'
import ui from '@atscript/ui/plugin'

export default {
  rootDir: 'src/main/atscript',
  plugins: [dbPlugin(), ui()],
  // The tables are created here by `npm run sync`, and the Java classes are made for the same database.
  db: { adapter: '@atscript/db-sqlite', connection: 'shop.db' },
}
