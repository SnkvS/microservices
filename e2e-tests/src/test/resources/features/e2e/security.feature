Feature: OAuth role enforcement with real provider tokens
  Scenario Outline: Storage permissions preserve state for read and rejected operations
    Given a storage definition owned by this security scenario
    When the "<role>" principal sends "<method>" to the storage API
    Then the security response is <status> and storage state is unchanged
    Examples:
      | role       | method | status |
      | none       | GET    | 401    |
      | none       | POST   | 401    |
      | none       | DELETE | 401    |
      | invalid    | GET    | 401    |
      | user       | GET    | 200    |
      | user       | POST   | 403    |
      | user       | DELETE | 403    |
      | unassigned | GET    | 403    |
      | admin      | GET    | 200    |
