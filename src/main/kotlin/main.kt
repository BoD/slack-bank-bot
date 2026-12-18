/*
 * This source is part of the
 *      _____  ___   ____
 *  __ / / _ \/ _ | / __/___  _______ _
 * / // / , _/ __ |/ _/_/ _ \/ __/ _ `/
 * \___/_/|_/_/ |_/_/ (_)___/_/  \_, /
 *                              /___/
 * repository.
 *
 * Copyright (C) 2023-present Benoit 'BoD' Lubek (BoD@JRAF.org)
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

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlinx.datetime.todayIn
import org.jraf.klibgocardless.client.GoCardlessClient
import org.jraf.klibgocardless.client.configuration.HttpConfiguration
import org.jraf.klibgocardless.client.configuration.HttpLoggingLevel
import org.jraf.klibgocardless.model.Transaction
import org.jraf.klibnanolog.logd
import org.jraf.klibnanolog.loge
import org.jraf.klibnanolog.logi
import org.jraf.klibnanolog.logw
import org.jraf.klibslack.client.SlackClient
import org.jraf.klibslack.client.configuration.ClientConfiguration
import org.jraf.slackbankbot.arguments.Account
import org.jraf.slackbankbot.arguments.Arguments
import org.jraf.slackbankbot.database.Database
import org.jraf.slackbankbot.googlesheets.GoogleSheetsClient
import java.io.File
import java.math.BigDecimal
import kotlin.system.exitProcess
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import org.jraf.klibgocardless.client.configuration.ClientConfiguration as GoCardlessClientConfiguration

private fun createGoCardlessClient(secretId: String, secretKey: String) = GoCardlessClient.newInstance(
  GoCardlessClientConfiguration(
    secretId = secretId,
    secretKey = secretKey,
//    httpConfiguration = HttpConfiguration(httpProxy = HttpProxy(host = "localhost", port = 8888))
    httpConfiguration = HttpConfiguration(loggingLevel = HttpLoggingLevel.ALL),
  ),
)

suspend fun main(args: Array<String>) {
  logi("Hello World!")
  val arguments = Arguments(args)
  when {
    arguments.isBotSubcommand -> startBot(arguments.botSubcommand)
    arguments.isRenewSubcommand -> renew(arguments.renewSubcommand)
    else -> {
      loge("Unknown subcommand")
      exitProcess(-1)
    }
  }
}

private suspend fun renew(arguments: Arguments.Renew) {
  val goCardlessClient = createGoCardlessClient(arguments.goCardlessSecretId, arguments.goCardlessSecretKey)
  val agreementId = goCardlessClient.createEndUserAgreement(institutionId = arguments.institutionId).getOrThrow()
  logd("userAgreementId=$agreementId")
  val requisitionLink = goCardlessClient.createRequisition(
    institutionId = arguments.institutionId,
    agreementId = agreementId,
  ).getOrThrow()
  logi("Go to this link: $requisitionLink")
}

private suspend fun startBot(arguments: Arguments.Bot) {
  val goCardlessClient = createGoCardlessClient(arguments.goCardlessSecretId, arguments.goCardlessSecretKey)

  val slackClient = SlackClient.newInstance(ClientConfiguration("", arguments.slackAuthToken))

  val googleSheetsClient = GoogleSheetsClient(File("/google-sheets-tokens"))

  val lastTransactions = mutableMapOf<Account, List<Transaction>>()
  val databases: Map<Account, Database> = arguments.accounts.associateWith {
    Database(File("/databases/${it.name.sanitizeFileName()}.db"))
  }
  while (true) {
    try {
      var text = ""
      logd("accountArguments=${arguments.accounts}")
      for ([i, account] in arguments.accounts.withIndex()) {
        logd(
          """
        

              -----------------------------------------------------------------------------------------
              account=$account (${i + 1}/${arguments.accounts.size})
              -----------------------------------------------------------------------------------------
              """.trimIndent(),
        )

        // Balance
        val balanceResult = goCardlessClient.getBalance(account.id)
        balanceResult.onSuccess { balance ->
          logd("balance=$balance")

          // Save balance to db
          val database = databases[account]!!
          database.insertOrUpdateBalance(
            Database.Balance(
              date = Clock.System.todayIn(TimeZone.UTC),
              amount = balance,
            ),
          )

          // Upload balances to Google Sheets
          try {
            uploadBalancesToGoogleSheets(
              client = googleSheetsClient,
              database = database,
              account = account,
            )
          } catch (t: Throwable) {
            if (t is CancellationException) {
              currentCoroutineContext().ensureActive()
            }
            loge(t, "Error uploading balances to Google Sheets for ${account.name}")
            text += "_${account.name}_\n:warning: Error uploading balances to Google Sheets: ${t.message}\n\n"
          }
        }

        // Transactions
        val transactionsResult = goCardlessClient.getTransactions(account.id)
        transactionsResult.fold(
          onFailure = { error ->
            logw(error, "Error getting transactions")
            text += "_${account.name}_\n:warning: Error getting transactions: ${error.message}\n\n"
          },
          onSuccess = { transactions ->
            logd("transactions=${transactions.joinToString("\n")}")
            val transactions = transactions
              // We get the same transactions multiple times with different internal ids - so remove duplicates based on
              // equals/hashCode which is based on the transaction date, amount and label.
              .distinct()

            val database = databases[account]!!
            // Save transactions to db
            logd("Saving ${transactions.size} transactions to ${account.name} db")
            saveTransactions(
              transactions = transactions,
              database = database,
            )

            // Upload transactions to Google Sheets
            logd("Uploading all ${account.name} transactions to Google Sheets")
            try {
              uploadTransactionsToGoogleSheets(
                client = googleSheetsClient,
                database = database,
                account = account,
              )
            } catch (t: Throwable) {
              if (t is CancellationException) {
                currentCoroutineContext().ensureActive()
              }
              loge(t, "Error uploading transactions to Google Sheets for ${account.name}")
              text += "_${account.name}_\n:warning: Error uploading transactions to Google Sheets: ${t.message}\n\n"
            }

            val lastTransactionsForAccount = lastTransactions[account].orEmpty().toSet()
            if (lastTransactionsForAccount.isEmpty()) {
              logd("No last transactions for account ${account.name}: skipping")
            } else {
              val newTransactions = transactions - lastTransactionsForAccount
              logd("newTransactions=${newTransactions.joinToString("\n")}")
              if (newTransactions.isNotEmpty()) {
                // Account name
                text += "_*${account.name}*_\n"

                val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
                val startOfThisMonth = today.minus(today.day - 1, DateTimeUnit.DAY)
                val startOf1MonthAgo = startOfThisMonth.minus(1, DateTimeUnit.MONTH)
                val startOf2MonthsAgo = startOfThisMonth.minus(2, DateTimeUnit.MONTH)

                val transactionsWithoutIgnoredOnes = transactions.filterNot { transaction ->
                  arguments.ignoreInSpentEarned.any { regex -> regex.toRegex().containsMatchIn(transaction.label) }
                }
                // Spent/earned 2 month ago
                val [spent2MonthsAgo, earned2MonthsAgo, net2MonthsAgo] = transactionsWithoutIgnoredOnes.spentEarnedNet(
                  startDateInclusive = startOf2MonthsAgo,
                  endDateExclusive = startOf1MonthAgo,
                )
                text += ":calendar: ${startOf2MonthsAgo.monthName()}: " +
                    "earned ${earned2MonthsAgo.formatted()}, " +
                    "spent ${spent2MonthsAgo.formatted()}, " +
                    "net ${net2MonthsAgo.formatted(withEmoji = true)}\n\n"

                // Spent/earned 1 month ago
                val [spentLastMonth, earnedLastMonth, netLastMonth] = transactionsWithoutIgnoredOnes.spentEarnedNet(
                  startDateInclusive = startOf1MonthAgo,
                  endDateExclusive = startOfThisMonth,
                )
                text += ":calendar: ${startOf1MonthAgo.monthName()}: " +
                    "earned ${earnedLastMonth.formatted()}, " +
                    "spent ${spentLastMonth.formatted()}, " +
                    "net ${netLastMonth.formatted(withEmoji = true)}\n\n"

                // Transactions
                for (transaction in newTransactions) {
                  val transactionText =
                    "${transaction.amount.formatted(withEmoji = true)} - ${transaction.label}\n"
                  logd(transactionText)
                  text += transactionText
                }

                // Spent/earned this month
                val [spentThisMonth, earnedThisMonth, netThisMonth] = transactionsWithoutIgnoredOnes.spentEarnedNet(
                  startDateInclusive = startOfThisMonth,
                  endDateExclusive = null,
                )
                text += ":sum: This month: " +
                    "earned ${earnedThisMonth.formatted()}, " +
                    "spent ${spentThisMonth.formatted()}, " +
                    "net ${netThisMonth.formatted(withEmoji = true)}\n"

                // Balance
                text += if (balanceResult.isFailure) {
                  val e = balanceResult.exceptionOrNull()!!
                  logw(e, "Could not get balance for ${account.name}")
                  ":warning: Could not get balance for _${account.name}_: ${e.message}\n\n"
                } else {
                  ":moneybag: Current balance: ${balanceResult.getOrThrow().formatted()}\n\n"
                }
              }
            }

            lastTransactions[account] = transactions
          },
        )
      }

      logd("text=$text")
      if (text.isNotEmpty()) {
        slackClient.chatPostMessage(text = text, channel = arguments.slackChannel)
      }

    } catch (t: Throwable) {
      if (t is CancellationException) {
        currentCoroutineContext().ensureActive()
      }
      logw(t, "Caught exception in main loop")
    }

    logd(
      """
      Sleep 6 hours
      ===========================================================================


      """.trimIndent(),
    )
    delay(6.hours + 10.minutes) // Add a few minutes because it looks like the backend is not exactly precise in its rate limiting.
  }
}

private suspend fun saveTransactions(
  transactions: List<Transaction>,
  database: Database
) {
  for (transaction in transactions) {
    database.insertOrUpdateTransaction(
      Database.Transaction(
        id = transaction.internalId,
        date = transaction.date,
        amount = transaction.amount,
        label = transaction.label,
      ),
    )
  }
}

private suspend fun uploadTransactionsToGoogleSheets(
  client: GoogleSheetsClient,
  database: Database,
  account: Account
) {
  val allTransactions = database.getAllTransactions()
  client.uploadTransactions(
    spreadsheetId = account.googleSheetsDocId,
    allTransactions = allTransactions,
  )
}

private suspend fun uploadBalancesToGoogleSheets(
  client: GoogleSheetsClient,
  database: Database,
  account: Account
) {
  val allBalances = database.getAllBalances()
  client.uploadBalances(
    spreadsheetId = account.googleSheetsDocId,
    allBalances = allBalances,
  )
}

private fun LocalDate.monthName(): String =
  month.name.lowercase().replaceFirstChar { it.uppercase() }

private fun List<Transaction>.spentEarnedNet(
  startDateInclusive: LocalDate,
  endDateExclusive: LocalDate?,
): Triple<BigDecimal, BigDecimal, BigDecimal> {
  val lastMonthAmounts =
    filter { it.date >= startDateInclusive && (endDateExclusive == null || it.date < endDateExclusive) }
      .map { it.amount }
  val spentLastMonth =
    lastMonthAmounts.filter { it.signum() < 0 }.reduceOrNull { acc, amount -> acc + amount }
      ?: BigDecimal.ZERO
  val earnedLastMonth =
    lastMonthAmounts.filter { it.signum() > 0 }.reduceOrNull { acc, amount -> acc + amount }
      ?: BigDecimal.ZERO
  val netLastMonth = earnedLastMonth + spentLastMonth
  return Triple(spentLastMonth, earnedLastMonth, netLastMonth)
}

private fun BigDecimal.emoji() = if (signum() < 0) "🔻" else ":small_green_triangle:"

private fun BigDecimal.formatted(withEmoji: Boolean = false) = if (withEmoji) {
  emoji() + " "
} else {
  ""
} + "*" + String.format("%.2f", this).withSpaces() + " €*"

private fun String.withSpaces(): String {
  val parts = this.split(".")
  val integerPart = parts[0]
  val decimalPart = if (parts.size > 1) parts[1] else null
  val integerPartWithSpaces = integerPart.reversed().chunked(3).joinToString(" ").reversed()
  return if (decimalPart != null) {
    "$integerPartWithSpaces.$decimalPart"
  } else {
    integerPartWithSpaces
  }
}

private fun String.sanitizeFileName(): String =
  replace(Regex("[^a-zA-Z0-9._-]"), "_")
