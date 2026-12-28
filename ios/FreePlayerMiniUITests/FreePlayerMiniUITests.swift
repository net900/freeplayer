import XCTest

final class FreePlayerMiniUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    private func launch(_ scenario: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-fp-ui-fixture", scenario]
        app.launch()
        return app
    }

    func testV2LoginAndCloudFavoritesUI() throws {
        let app = launch("v2")
        let accountButton = app.buttons["library-account-button"]
        XCTAssertTrue(accountButton.waitForExistence(timeout: 15), "Library account entry did not appear")
        accountButton.tap()

        let account = app.textFields["login-field-account"]
        XCTAssertTrue(account.waitForExistence(timeout: 10), "V2 login account field did not appear")
        account.tap()
        account.typeText("tester")

        let password = app.secureTextFields["login-field-password"]
        XCTAssertTrue(password.waitForExistence(timeout: 5), "V2 login password field did not appear")
        password.tap()
        password.typeText("secret")

        let submit = app.buttons["login-submit"]
        XCTAssertTrue(submit.waitForExistence(timeout: 5), "V2 login submit button did not appear")
        if !submit.isHittable { app.swipeUp() }
        submit.tap()

        let favorite = app.buttons["library-entry-ui-v2-favorite"]
        XCTAssertTrue(favorite.waitForExistence(timeout: 15), "Cloud favorite row did not appear after V2 login")
        XCTAssertEqual(app.buttons["library-account-button"].label, "账号信息")
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "v2-login-cloud-favorites"
        shot.lifetime = .keepAlways
        add(shot)
    }

    func testPlayerControlsUI() throws {
        let app = launch("player")
        let title = app.buttons["player-title"]
        XCTAssertTrue(title.waitForExistence(timeout: 15), "Player screen did not present")
        XCTAssertTrue(title.label.contains("播放器交互测试"), "Unexpected player title: \(title.label)")

        let more = app.buttons["player-more"]
        if !more.waitForExistence(timeout: 3) {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.45)).tap()
        }
        XCTAssertTrue(more.waitForExistence(timeout: 5), "Player more button did not appear")
        more.tap()

        let aspect = app.buttons["player-option-aspect"]
        XCTAssertTrue(aspect.waitForExistence(timeout: 5), "Player aspect option did not appear")
        aspect.tap()
        let zoom = app.buttons["player-aspect-zoom"]
        XCTAssertTrue(zoom.waitForExistence(timeout: 5), "Player aspect sheet did not appear")
        zoom.tap()

        XCTAssertTrue(more.waitForExistence(timeout: 5), "Player more button did not return after sheet close")
        more.tap()
        let speed = app.buttons["player-option-speed"]
        XCTAssertTrue(speed.waitForExistence(timeout: 5), "Player speed option did not appear")
        speed.tap()
        XCTAssertTrue(app.staticTexts["播放倍速"].waitForExistence(timeout: 5), "Speed sheet did not appear")
        XCTAssertTrue(app.sliders["播放倍速"].exists, "Speed slider missing")

        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "player-speed-sheet"
        shot.lifetime = .keepAlways
        add(shot)
        app.buttons["关闭"].firstMatch.tap()
    }

    func testTogetherCrossSourceJoinUI() throws {
        let app = launch("together")
        let together = app.buttons["together-entry"]
        XCTAssertTrue(together.waitForExistence(timeout: 15), "Together entry did not appear")
        together.tap()

        let title = app.buttons["player-title"]
        XCTAssertTrue(title.waitForExistence(timeout: 15), "Together cross-source join did not open player")
        XCTAssertTrue(title.label.contains("跨源一起看作品"),
                      "Together player title mismatch: \(title.label)")
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "together-cross-source-player"
        shot.lifetime = .keepAlways
        add(shot)
    }
}
