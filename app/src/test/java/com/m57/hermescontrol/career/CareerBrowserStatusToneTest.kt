package com.m57.hermescontrol.career

import org.junit.Assert.assertEquals
import org.junit.Test

class CareerBrowserStatusToneTest {
    @Test
    fun progressMessagesAreBusy() {
        assertEquals(CareerBrowserStatusTone.BUSY, careerBrowserStatusTone("読み込み中…"))
        assertEquals(CareerBrowserStatusTone.BUSY, careerBrowserStatusTone("Hermesの保存済み接続を確認中…"))
    }

    @Test
    fun failuresNeedAttentionEvenWhenTheyMentionLoading() {
        assertEquals(
            CareerBrowserStatusTone.ATTENTION,
            careerBrowserStatusTone("接続先またはプロフィールが変わりました。"),
        )
        assertEquals(
            CareerBrowserStatusTone.ATTENTION,
            careerBrowserStatusTone("このログインフォームには自動入力できません。手動で入力してください。"),
        )
    }

    @Test
    fun completedStepsAreDoneAndGuidanceIsInfo() {
        assertEquals(CareerBrowserStatusTone.DONE, careerBrowserStatusTone("ページを読み込みました。"))
        assertEquals(
            CareerBrowserStatusTone.DONE,
            careerBrowserStatusTone("パスワードを入力しました。内容を確認し、ログインボタンを押してください。"),
        )
        assertEquals(
            CareerBrowserStatusTone.INFO,
            careerBrowserStatusTone("パスワード欄を待っています。サイトの次へ進む操作をしてください。"),
        )
        assertEquals(
            CareerBrowserStatusTone.ATTENTION,
            careerBrowserStatusTone(CareerBrowserCredentialFailure.SESSION_REQUIRED.userMessage),
        )
    }

    @Test
    fun statusDetailsAvoidDuplicatingIdenticalCredentialFailure() {
        val failure = CareerBrowserCredentialFailure.SESSION_REQUIRED.userMessage
        assertEquals(
            listOf(
                "接続先" to "https://axol.jp",
                "ログイン情報" to failure,
            ),
            careerBrowserStatusDetailRows("https://axol.jp", failure, failure),
        )
        assertEquals(
            listOf(
                "接続先" to "https://axol.jp",
                "状態" to "ページを読み込みました。",
                "ログイン情報" to failure,
            ),
            careerBrowserStatusDetailRows("https://axol.jp", "ページを読み込みました。", failure),
        )
        assertEquals(
            listOf(
                "接続先" to "確認中",
                "状態" to "ページを表示中",
            ),
            careerBrowserStatusDetailRows(null, "", null),
        )
    }
}
