/*
 * This source is part of the
 *      _____  ___   ____
 *  __ / / _ \/ _ | / __/___  _______ _
 * / // / , _/ __ |/ _/_/ _ \/ __/ _ `/
 * \___/_/|_/_/ |_/_/ (_)___/_/  \_, /
 *                              /___/
 * repository.
 *
 * Copyright (C) 2026-present Benoit 'BoD' Lubek (BoD@JRAF.org)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.jraf.slackbankbot.database

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.synchronous
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import org.jraf.slackbankbot.database.internal.InternalDatabase
import org.jraf.slackbankbot.database.internal.TransactionsQueries
import java.io.File
import java.math.BigDecimal
import java.util.Properties

class Database(
  private val databaseFile: File,
) {
  private val mutex = Mutex()
  private var isInitialized = false

  private lateinit var recordQueries: TransactionsQueries

  private suspend fun init() {
    if (isInitialized) return
    mutex.withLock {
      if (isInitialized) return
      val driver: SqlDriver = JdbcSqliteDriver("jdbc:sqlite:${databaseFile.absolutePath}", Properties())
      recordQueries = InternalDatabase(driver).transactionsQueries
      withContext(Dispatchers.IO) {
        maybeCreateOrMigrateSchema(driver)
      }
      isInitialized = true
    }
  }

  private fun maybeCreateOrMigrateSchema(driver: SqlDriver) {
    val oldVersion = driver.executeQuery(
      null,
      "PRAGMA user_version",
      { cursor ->
        val ret = if (cursor.next().value) {
          cursor.getLong(0)?.toInt()
        } else {
          null
        }
        QueryResult.Value(ret ?: 0)
      },
      0,
    ).value.toLong()

    val schema = InternalDatabase.Schema.synchronous()
    val newVersion = schema.version

    if (oldVersion == 0L) {
      schema.create(driver)
      driver.execute(null, "PRAGMA user_version=$newVersion", 0)
    } else if (oldVersion < newVersion) {
      schema.migrate(driver, oldVersion, newVersion)
      driver.execute(null, "PRAGMA user_version=$newVersion", 0)
    }
  }

  data class Transaction(
    val id: String,
    val date: LocalDate,
    val amount: BigDecimal,
    val label: String,
  )

  suspend fun insertOrUpdateTransaction(transaction: Transaction) {
    init()
    recordQueries.insertOrUpdate(
      id = transaction.id,
      date = transaction.date.toString(),
      amountCents = (transaction.amount * BigDecimal(100)).toLong(),
      label = transaction.label,
    )
  }

  suspend fun getAllTransactions(): List<Transaction> {
    init()
    return recordQueries.selectAll { id, date, amountCents, label ->
      Transaction(
        id = id,
        date = LocalDate.parse(date),
        amount = BigDecimal(amountCents).divide(BigDecimal(100)),
        label = label,
      )
    }.awaitAsList()
  }
}

// Initial CSV import
//suspend fun main() {
//  val df = DataFrame.readCsv(
//    File("/Users/bod/Tmp/Caisse_d_Epargne.csv"),
//    delimiter = ';',
//    parserOptions = ParserOptions(
//      locale = Locale.FRANCE,
//      dateTime = DateTimeParserOptions.Kotlin.withFormat(
//        LocalDate.Format {
//          day(padding = Padding.ZERO)
//          char('/')
//          monthNumber(padding = Padding.ZERO)
//          char('/')
//          year()
//        },
//      ),
//    ),
//    colTypes = mapOf(
//      "Debit" to ColType.String,
//      "Credit" to ColType.String,
//    ),
//  )
//
//  val database = Database(File("/Users/bod/Tmp/Caisse_d_Epargne.db"))
//  for ((index, row) in df.rowsReversed().withIndex()) {
//    val amount = row["Credit"]?.toString() ?: row["Debit"].toString()
//    val label = listOfNotNull(row["Libelle simplifie"], row["Libelle operation"], row["Reference"], row["Informations complementaires"]).joinToString(" / ")
//      .trim()
//    database.insertOrUpdateTransaction(
//      Database.Transaction(
//        id = "csvImport-${index.toString().padStart(4, '0')}",
//        date = row["Date de comptabilisation"] as LocalDate,
//        amount = BigDecimal(amount.replace(",", ".").replace(" ", "")),
//        label = label,
//      ),
//    )
//  }
//}
