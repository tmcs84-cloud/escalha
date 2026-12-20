package pt.tiago.horas

/** Versão dos colegas: só GNR e notas, sem muros, pagamentos nem ligação à folha. */
val COLEGAS: Boolean = BuildConfig.COLEGAS

/** Número na escala por omissão: o do Tiago; nos colegas, cada um põe o seu. */
val NUMERO_PADRAO: String = if (COLEGAS) "" else "921"
