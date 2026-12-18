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

package org.jraf.slackbankbot.googlesheets

import com.google.api.client.auth.oauth2.Credential
import com.google.api.client.extensions.java6.auth.oauth2.AuthorizationCodeInstalledApp
import com.google.api.client.extensions.jetty.auth.oauth2.LocalServerReceiver
import com.google.api.client.googleapis.auth.oauth2.GoogleAuthorizationCodeFlow
import com.google.api.client.googleapis.auth.oauth2.GoogleClientSecrets
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.JsonFactory
import com.google.api.client.json.gson.GsonFactory
import com.google.api.client.util.store.FileDataStoreFactory
import com.google.api.services.sheets.v4.Sheets
import com.google.api.services.sheets.v4.SheetsScopes
import com.google.api.services.sheets.v4.model.ValueRange
import org.jraf.klibnanolog.logd
import org.jraf.slackbankbot.database.Database
import java.io.File
import java.io.InputStreamReader

class GoogleSheetsClient(
  private val savedTokensDir: File,
) {
  private fun getCredentials(
    httpTransport: NetHttpTransport,
    jsonFactory: JsonFactory,
    savedTokensDir: File
  ): Credential? {
    // Load client secrets.
    val inputStream = GoogleSheetsClient::class.java.getResourceAsStream("/client_secret_credentials.json")!!
    val clientSecrets = GoogleClientSecrets.load(jsonFactory, InputStreamReader(inputStream))

    // Build flow and trigger user authorization request.
    val flow = GoogleAuthorizationCodeFlow.Builder(
      /* transport = */httpTransport,
      /* jsonFactory = */jsonFactory,
      /* clientSecrets = */clientSecrets,
      /* scopes = */listOf(SheetsScopes.SPREADSHEETS),
    )
      .setDataStoreFactory(FileDataStoreFactory(savedTokensDir))
      .setAccessType("offline")
      .build()
    val receiver = LocalServerReceiver.Builder().setPort(8888).build()
    return AuthorizationCodeInstalledApp(flow, receiver).authorize("user")
  }

  private fun getSheets(): Sheets {
    val httpTransport = NetHttpTransport.Builder().build()
    val jsonFactory: JsonFactory = GsonFactory.getDefaultInstance()
    val credentials = getCredentials(
      httpTransport = httpTransport,
      jsonFactory = jsonFactory,
      savedTokensDir = savedTokensDir,
    )
    return Sheets.Builder(
      /* transport = */ httpTransport,
      /* jsonFactory = */jsonFactory,
      /* httpRequestInitializer = */credentials,
    )
      .setApplicationName("SlackBankBot")
      .build()
  }

  fun uploadTransactions(
    spreadsheetId: String,
    allTransactions: List<Database.Transaction>
  ) {
    uploadRows(
      spreadsheetId = spreadsheetId,
      range = "Transactions!A2",
      rows = allTransactions.map { transaction ->
        listOf(
          transaction.id,
          transaction.date.toString(),
          transaction.amount.toString(),
          transaction.label,
        )
      },
    )
  }

  /** Writes balance dates and amounts to columns A and B, starting below the header. */
  fun uploadBalances(
    spreadsheetId: String,
    allBalances: List<Database.Balance>,
  ) {
    if (allBalances.isEmpty()) return
    uploadRows(
      spreadsheetId = spreadsheetId,
      range = "Balances!A2",
      rows = allBalances.map { balance ->
        listOf(
          balance.date.toString(),
          balance.amount.toDouble(),
        )
      },
    )
  }

  private fun uploadRows(
    spreadsheetId: String,
    range: String,
    rows: List<List<Any>>,
  ) {
    val response = getSheets().spreadsheets().values()
      .update(spreadsheetId, range, ValueRange().setValues(rows))
      .setValueInputOption("USER_ENTERED")
      .execute()
    logd("Updated cells: ${response.updatedCells}")
  }
}

//fun main() {
//  val googleSheetsClient = GoogleSheetsClient(File("google-sheets-tokens"))
//  val range = "Data!A2"
//  val response: ValueRange = googleSheetsClient.getSheets().spreadsheets().values().get("1tMtAXntBzkWjEMdI6ZF4UVvfPEOblGLeHxa7_TJL0wA", range).execute()
//  println(response.values)
//}
