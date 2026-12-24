import arbac from '@aooth/arbac-moost/plugin'
import dbPlugin from '@atscript/db/plugin'
import wf from '@atscript/moost-wf/plugin'
import ui from '@atscript/ui/plugin'

export default {
  rootDir: 'src/main/atscript',
  plugins: [dbPlugin(), ui(), wf(), arbac()],
  db: { adapter: '@atscript/db-sqlite', connection: process.env.ACCOUNTS_DB ?? 'accounts.db' },
}
