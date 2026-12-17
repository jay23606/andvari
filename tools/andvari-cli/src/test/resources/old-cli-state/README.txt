The state an operator's computer and server held after an enrolment with the command line and the server of
5 December 2026, kept so that the release command line is tested on files the old code really wrote
(OldCliStateReleaseDayTest).

How it was made, on one Linux computer, loopback only, every process with its own empty profile folder as its home:
  andvari setup --origin http://127.0.0.1:47613 --kind public --mode closed --data-dir server --env-file server.env
  andvari server                                  (on 127.0.0.1:47613, with the settings of server.env)
  andvari-cli operator enrol --link-file <a file holding the setup link> --email operator@example.com --age-confirm
      --kit-out old-kit --device-name "andvari-cli on test-pc"
  andvari-cli card show
  andvari-cli item put personal                   (one login: "Example login", user "operator")
  andvari-cli item list personal
  andvari-cli whoami
Then the server was stopped and its write-ahead file merged into the database file with the same SQLite driver.
The command line ran with no home named, so it used its default home, the folder .andvari-cli in the profile.
Master password "correct horse Battery 9 staple", given through the environment. Every secret here is a test value.

server.env
  The settings file setup wrote: the database and the blob folder named relative to the folder it ran in.
  SHA-256 2d57057e609b3ad3ec47185c5b9760ee155af4eac0d934071f56734b35538bdc
server/andvari.db
  The server's database: the instance, card 0, the operator account (genesis version 2, sign-in in the old form),
  its device, its session, its personal vault with the one item.
  SHA-256 52bb27390c67f9ef0565b3579af22ae090259b77cd6e2bbf582e92e0b7cb0127
server/server.lock
  The server's run lock as the server left it. The tests do not use it. (The blob folder was empty and is not kept.)
  SHA-256 aae63a735e905c9be45f5934d7c654e1a0253b10ce3e05990c75691580d3403b
cli-home/andvari-cli.lock, cli-home/device-state.json, cli-home/secure-state.json
  The command line's whole home folder (.andvari-cli), nothing left out: its lock file (empty), its device state
  (the pinned card, the known device, the account's records) and its secure store as one plain file (the saved session).
  SHA-256 e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 (andvari-cli.lock)
          f83828b288e2c3583a2caa24a071d4cb6116283ee341a11e5d9bcfeae94edbfd (device-state.json)
          f86bfc7383ed50f7f1c6b75ea7ff9625863cc3dab6d1dcc8df83bd75bb0b5c82 (secure-state.json)
old-kit
  The recovery kit the enrolment wrote.
  SHA-256 a0d29861f2fba37bcbbbd0389c03fb77ad9272926bd8221dfa170aaabdf75a16
