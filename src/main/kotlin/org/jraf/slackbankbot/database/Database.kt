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
import java.io.File
import java.math.BigDecimal
import java.util.Properties

class Database(
  private val databaseFile: File,
) {
  private val mutex = Mutex()

  private lateinit var database: InternalDatabase

  private suspend fun init() {
    mutex.withLock {
      if (::database.isInitialized) return
      database = withContext(Dispatchers.IO) {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${databaseFile.absolutePath}", Properties())
        val database = InternalDatabase(driver)
        database.transaction {
          maybeCreateOrMigrateSchema(driver)
        }
        database
      }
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
    database.transactionsQueries.insertOrUpdate(
      id = transaction.id,
      date = transaction.date.toString(),
      amountCents = (transaction.amount * BigDecimal(100)).toLong(),
      label = transaction.label,
    )
  }

  suspend fun getAllTransactions(): List<Transaction> {
    init()
    return database.transactionsQueries.selectAll { id, date, amountCents, label ->
      Transaction(
        id = id,
        date = LocalDate.parse(date),
        amount = BigDecimal(amountCents).divide(BigDecimal(100)),
        label = label,
      )
    }.awaitAsList()
  }

  /** The account balance recorded on [date]. */
  data class Balance(
    val date: LocalDate,
    val amount: BigDecimal,
  )

  /** Saves a daily balance, replacing any balance already saved for the same date. */
  suspend fun insertOrUpdateBalance(balance: Balance) {
    init()
    database.balancesQueries.insertOrUpdate(
      date = balance.date.toString(),
      amountCents = balance.amount.movePointRight(2).longValueExact(),
    )
  }

  /** Returns the account's balance history, newest date first. */
  suspend fun getAllBalances(): List<Balance> {
    init()
    return database.balancesQueries.selectAll { date, amountCents ->
      Balance(
        date = LocalDate.parse(date),
        amount = BigDecimal.valueOf(amountCents, 2),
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

//data class Statement(
//  val operations: List<StatementOperation>
//)
//
//data class StatementOperation(
//  @get:JsonPropertyDescription("Date of the operation with this format: yyyy-MM-dd e.g. \"2018-12-31\"")
//  val date: String,
//
//  @get:JsonPropertyDescription("Full label of the operation")
//  val label: String,
//
//  @get:JsonPropertyDescription("Amount of the operation, without currency, always use dot, either positive (credit) or negative (debit) e.g. \"123.45\" or \"-42.10\"")
//  val amount: String,
//)
//
//
//private val openAIClient = OpenAIOkHttpClient.builder()
//  .apiKey("xxx")
//  .build()
//
//private fun extractStatement(file: File): Statement {
//  val base64Url = "data:application/pdf;base64," + Base64.getEncoder().encodeToString(file.readBytes())
//  val responseInputFile: ResponseInputFile = ResponseInputFile.builder()
//    .fileData(base64Url)
//    .filename("bank-statement.pdf")
//    .build()
//  val responseInputImage = ResponseInputContent.ofInputFile(responseInputFile)
//
//  val responseInputItem = ResponseInputItem.ofMessage(
//    ResponseInputItem.Message.builder()
//      .role(ResponseInputItem.Message.Role.USER)
//      .addInputTextContent("Extract all the operations (credits, debits) from this bank statement. Include the full label for each operation (notice that some labels are multi-lined, in that case include all the lines separated with \" - \"). **IMPORTANT**: pay close attention to which column the amount is in: in the 'Débit' column (left), the operation is a debit (the amount must be returned as negative) / in the 'Crédit' column (right): positive amount. For instance, cheques are all almost certainly debits. Return the operations in the same order they are in the document.")
//      .addContent(responseInputImage)
//      .build(),
//  )
//  val responseCreateParams: StructuredResponseCreateParams<Statement> = ResponseCreateParams.builder()
//    .inputOfResponse(listOf(responseInputItem))
//    .model(ChatModel.GPT_5_4_MINI)
//    .text(Statement::class.java)
//    .build()
//
//  val statement =
//    openAIClient.responses().create(responseCreateParams).output()
//      .map { it.message().get() }
//      .flatMap { it.content() }
//      .map { it.outputText().get() }
//      .first()
//  return statement
//}
//
//suspend fun main() {
//  val dir = File("/Users/bod/Tmp/releves-jean-lubek")
//  for (file in dir.listFiles().sorted()) {
//    if (file.name.startsWith("xxx")) continue
//    println(file)
//
//    readln()
//
//    val statement = extractStatement(file)
//    println(statement.operations.joinToString("\n") { "${it.date} | ${it.amount} | ${it.label}" })
//
//    val database = Database(File("/Users/bod/Tmp/Caisse_d_Epargne.db"))
//    for ((index, operation) in statement.operations.withIndex()) {
//      database.insertOrUpdateTransaction(
//        Database.Transaction(
//          id = "pdfImport-${file.nameWithoutExtension}-${index.toString().padStart(4, '0')}",
//          date = LocalDate.parse(operation.date),
//          amount = BigDecimal(operation.amount),
//          label = operation.label,
//        ),
//      )
//    }
//    file.renameTo(File(file.parentFile, "xxx-${file.name}"))
//  }
// }
